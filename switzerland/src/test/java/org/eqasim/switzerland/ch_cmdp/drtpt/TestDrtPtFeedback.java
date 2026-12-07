package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eqasim.switzerland.ch_cmdp.drtpt.ToyDrtPtScenario.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.Event;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.core.utils.io.IOUtils;

/**
 * Step 7: the feedback loop on the toy scenario. The DRT requests of iteration k-1 feed the {@link PooledDrtEstimator},
 * and the routing copy and the expectations of iteration k are built from its estimates (spec 4.1).
 *
 * <p>Six agents ride from the gare stop to the corridor stop between 08:00 and 08:25 (one stop pair, one period), so
 * after one iteration the pair has six pooled observations, more than {@code minObs} = 3.
 */
public class TestDrtPtFeedback {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private static final String FROM = "8570514:drt0.link:f0";
	private static final String TO = "8583521:drt3.link:f5";

	@Test
	public void theEstimatesOfIterationOneComeFromTheRequestsOfIterationZero() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 2, 900.0, true, 0, 2, false);

		List<Map<String, String>> convergence = csv(outcome.output.resolve("drt_pseudo_convergence.csv"));
		assertEquals("one row per iteration", 3, convergence.size());
		List<Double> waits0 = waits(outcome.eventsByIteration.get(0), 900.0);
		List<Double> waits1 = waits(outcome.eventsByIteration.get(1), 900.0);
		assertEquals(6, waits0.size());

		// iteration 0 runs on the prior, iteration 1 on one pooled iteration, iteration 2 on two
		assertEquals("0", convergence.get(0).get("pooledIterations"));
		assertEquals("1", convergence.get(1).get("pooledIterations"));
		assertEquals(String.valueOf(waits0.size()), convergence.get(1).get("pooledRequests"));
		assertEquals("2", convergence.get(2).get("pooledIterations"));
		assertEquals(String.valueOf(waits0.size() + waits1.size()), convergence.get(2).get("pooledRequests"));

		// the pair's W in iteration 1: the 0.75 quantile of the waits of iteration 0, at the pair level
		Map<String, String> prior = scheduleRow(outcome.output.resolve("drt_pseudo_schedule_iter0.csv.gz"), 0);
		assertEquals("5", prior.get("wait_level"));
		assertEquals(300.0, Double.parseDouble(prior.get("wait_s")), 1e-6);

		Map<String, String> fed = scheduleRow(outcome.output.resolve("drt_pseudo_schedule_iter1.csv.gz"), 0);
		assertEquals("1", fed.get("wait_level"));
		double expectedWait = PooledDrtEstimator.quantile(waits0.stream().mapToDouble(Double::doubleValue).toArray(),
				0.75);
		assertEquals(expectedWait, Double.parseDouble(fed.get("wait_s")), 0.05);
		assertNotEquals("the toy waits are not exactly the prior", 300.0, expectedWait, 1e-6);

		// the cells file of iteration 1 has the (town, period 0) cell from the observations
		List<Map<String, String>> cells = csv(outcome.output.resolve("drt_pseudo_cells_iter1.csv"));
		Map<String, String> town0 = cells.stream()
				.filter(c -> c.get("group").equals(DrtStopGroups.TOWN) && c.get("period").equals("0")).findFirst()
				.orElseThrow();
		assertEquals("2", town0.get("wait_level"));
		assertEquals(String.valueOf(waits0.size()), town0.get("wait_nObs"));

		// the routing copy is rebuilt at every iteration start, and the observations per iteration are logged
		assertEquals(3, csv(outcome.output.resolve("drt_routing_rebuild.csv")).size());
		List<Map<String, String>> observations = csv(outcome.output.resolve("drt_observations.csv"));
		assertEquals(3, observations.size());
		assertEquals(String.valueOf(waits0.size()), observations.get(0).get("observations"));
		assertEquals("0", observations.get(0).get("incomplete"));
		assertEquals("0", observations.get(0).get("outsideStops"));
		assertEquals("false", observations.get(0).get("frozen"));
	}

	@Test
	public void afterTheFreezeIterationTheEstimatesStayAndTheRoutingIsNotRebuilt() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 2, 900.0, true, 0, 2, false,
				drtPt -> drtPt.freezeAfterIteration = 0);

		List<Map<String, String>> convergence = csv(outcome.output.resolve("drt_pseudo_convergence.csv"));
		assertEquals("1", convergence.get(1).get("pooledIterations"));
		assertEquals("the observations of iteration 1 are not added", "1", convergence.get(2).get("pooledIterations"));

		List<Map<String, String>> rebuilds = csv(outcome.output.resolve("drt_routing_rebuild.csv"));
		assertEquals("rebuilt for iterations 0 and 1 only", List.of("0", "1"),
				rebuilds.stream().map(r -> r.get("iteration")).toList());

		List<Map<String, String>> observations = csv(outcome.output.resolve("drt_observations.csv"));
		assertEquals("false", observations.get(0).get("frozen"));
		assertEquals("true", observations.get(1).get("frozen"));

		Map<String, String> w1 = scheduleRow(outcome.output.resolve("drt_pseudo_schedule_iter1.csv.gz"), 0);
		Map<String, String> w2 = scheduleRow(outcome.output.resolve("drt_pseudo_schedule_iter2.csv.gz"), 0);
		assertEquals(w1.get("wait_s"), w2.get("wait_s"));
		assertEquals(w1.get("ride_s"), w2.get("ride_s"));
	}

	@Test
	public void rejectionsEnterTheRejectionRate() throws Exception {
		// a maximum wait of 60 s with one vehicle: most requests are rejected
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 1, 60.0, true, 0, 1, false);
		long rejected0 = outcome.eventsByIteration.get(0).stream().filter(e -> e instanceof PassengerRequestRejectedEvent)
				.count();
		assertTrue("the toy must produce rejections", rejected0 > 0);

		Map<String, String> fed = scheduleRow(outcome.output.resolve("drt_pseudo_schedule_iter1.csv.gz"), 0);
		assertEquals(rejected0 / 6.0, Double.parseDouble(fed.get("rejection")), 1e-4);
		assertEquals("1", fed.get("rejection_level"));
	}

	/** Waits of the requests of one iteration; a rejected request counts as maxWait (rejectedAsMaxWait). */
	private static List<Double> waits(List<Event> events, double maxWait) {
		Map<Id<Request>, Double> submitted = new HashMap<>();
		List<Double> waits = new ArrayList<>();
		for (Event event : events) {
			if (event instanceof DrtRequestSubmittedEvent s) {
				submitted.put(s.getRequestId(), s.getTime());
			} else if (event instanceof PassengerPickedUpEvent p && submitted.containsKey(p.getRequestId())) {
				waits.add(p.getTime() - submitted.get(p.getRequestId()));
			} else if (event instanceof PassengerRequestRejectedEvent r && submitted.containsKey(r.getRequestId())) {
				waits.add(maxWait);
			}
		}
		return waits;
	}

	private static Map<String, String> scheduleRow(Path file, int period) throws IOException {
		return csv(file).stream().filter(r -> r.get("from").equals(FROM) && r.get("to").equals(TO)
				&& r.get("period").equals(String.valueOf(period))).findFirst().orElseThrow();
	}

	private static List<Map<String, String>> csv(Path file) throws IOException {
		assertTrue("missing " + file, Files.exists(file));
		List<Map<String, String>> rows = new ArrayList<>();
		try (BufferedReader reader = IOUtils.getBufferedReader(file.toString())) {
			List<String> header = Arrays.asList(reader.readLine().split(","));
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				String[] values = line.split(",", -1);
				Map<String, String> row = new HashMap<>();
				for (int i = 0; i < header.size(); i++) {
					row.put(header.get(i), values[i]);
				}
				rows.add(row);
			}
		}
		return rows;
	}
}
