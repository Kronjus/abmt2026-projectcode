package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Estimate;
import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Observation;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.events.IterationStartsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.core.controler.listener.IterationStartsListener;
import org.matsim.core.utils.io.IOUtils;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import com.google.inject.Inject;
import com.google.inject.Singleton;

/**
 * The feedback loop of the pseudo schedule (spec 4.1, step 7). What the DRT did in iteration k-1 sets what the agents
 * expect of it in iteration k:
 * <ol>
 * <li>At the end of iteration k-1 the requests of the day are taken from {@link DrtObservationCollector}.</li>
 * <li>At the start of iteration k, before the replanning, they are added to the {@link PooledDrtEstimator} (unless the
 * estimates are frozen, {@code freezeAfterIteration}), and the routing copy is rebuilt with the new W and T. The
 * utility reads the same estimator ({@link DrtPtExpectations}), so routing and mode choice see the same numbers.</li>
 * </ol>
 * Nothing changes during the replanning, which is multithreaded (risk R6).
 *
 * <p>Outputs: {@code drt_observations.csv} (requests per iteration, left-out requests, frozen or not),
 * {@code drt_pseudo_convergence.csv} (levels used, pooled sample, change of W and r, oscillating cells),
 * {@code drt_pseudo_cells_iter<k>.csv} (the origin group x period cells) and {@code drt_pseudo_schedule_iter<k>.csv.gz}
 * (W, T and r of every stop pair and period, with the level used; T before the padding at the rail interchange).
 * The estimates of iteration k are the ones its routing and utility use.
 */
@Singleton
public class DrtFeedbackListener implements IterationStartsListener, IterationEndsListener {
	private static final Logger LOG = LogManager.getLogger(DrtFeedbackListener.class);

	private final DrtPtRoutingData routingData;
	private final DrtPtExpectations expectations;
	private final DrtObservationCollector collector;
	private final DrtPtConfigGroup config;
	private final OutputDirectoryHierarchy output;

	private List<Observation> pending;
	private int pendingIteration = -1;

	@Inject
	DrtFeedbackListener(DrtPtRoutingData routingData, DrtPtExpectations expectations, DrtObservationCollector collector,
			Config config, OutputDirectoryHierarchy output) {
		this.routingData = routingData;
		this.expectations = expectations;
		this.collector = collector;
		this.config = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		this.output = output;
	}

	/** True if the observations of this iteration are no longer added to the estimator. */
	boolean frozen(int iteration) {
		return config.freezeAfterIteration >= 0 && iteration > config.freezeAfterIteration;
	}

	@Override
	public void notifyIterationEnds(IterationEndsEvent event) {
		int iteration = event.getIteration();
		pending = collector.observations();
		pendingIteration = iteration;
		long rejected = pending.stream().filter(Observation::rejected).count();
		appendObservations(iteration, pending.size(), rejected, collector.incompleteRequests(),
				collector.requestsOutsideStops(), frozen(iteration));
		LOG.info("DRT-in-PT feedback, iteration {}: {} observations ({} rejected), {} incomplete, {} outside the stops{}",
				iteration, pending.size(), rejected, collector.incompleteRequests(), collector.requestsOutsideStops(),
				frozen(iteration) ? ", frozen: not added" : "");
	}

	@Override
	public void notifyIterationStarts(IterationStartsEvent event) {
		int iteration = event.getIteration();
		PooledDrtEstimator estimator = expectations.estimator();

		boolean added = false;
		if (pending != null && !frozen(pendingIteration)) {
			estimator.addIteration(pendingIteration, pending);
			added = true;
		}
		pending = null;

		// the routing copy of the first iteration is already built from the prior, before the first replanning
		if (added && routingData.snapshot().iteration() != iteration) {
			routingData.rebuild(iteration, times(estimator, routingData));
		}

		List<TransitStopFacility[]> pairs = routingData.pairs();
		writeDiagnostics(iteration, estimator, pairs);
	}

	/** W and T of the synthetic lines, from the estimator: one source of truth with the utility. */
	static SyntheticScheduleBuilder.Times times(PooledDrtEstimator estimator, DrtPtRoutingData data) {
		return new SyntheticScheduleBuilder.Times() {
			@Override
			public double wait_s(String group, int period, TransitStopFacility from, TransitStopFacility to) {
				return estimator.wait(group, period, from.getId().toString(), to.getId().toString()).value();
			}

			@Override
			public double ride_s(String group, int period, TransitStopFacility from, TransitStopFacility to) {
				return estimator.rideTime(group, period, data.freeFlow_s(from, to));
			}
		};
	}

	private void writeDiagnostics(int iteration, PooledDrtEstimator estimator, List<TransitStopFacility[]> pairs) {
		Set<String> groups = new TreeSet<>();
		List<String[]> pairIds = new ArrayList<>(pairs.size());
		for (TransitStopFacility[] pair : pairs) {
			groups.add(routingData.group(pair[0]));
			pairIds.add(new String[] { pair[0].getId().toString(), pair[1].getId().toString() });
		}
		PooledDrtEstimator.Diagnostics diagnostics = estimator.diagnostics(iteration, groups, pairIds);
		try {
			PooledDrtEstimator.appendConvergence(Path.of(output.getOutputFilename("drt_pseudo_convergence.csv")),
					diagnostics);
			PooledDrtEstimator.writeCells(Path.of(output.getOutputFilename("drt_pseudo_cells_iter" + iteration + ".csv")),
					diagnostics);
			writeSchedule(Path.of(output.getOutputFilename("drt_pseudo_schedule_iter" + iteration + ".csv.gz")),
					estimator, pairs);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		LOG.info("DRT-in-PT pseudo schedule, iteration {}: {} pooled requests over {} iterations, W levels {}, "
				+ "r levels {}, mean |dW| {} s, mean |dr| {}, oscillating cells {}", iteration,
				diagnostics.pooledRequests, diagnostics.pooledIterations, diagnostics.waitLevels,
				diagnostics.rejectionLevels, diagnostics.meanAbsDeltaWait_s, diagnostics.meanAbsDeltaRejection,
				diagnostics.oscillatingCells);
	}

	private void writeSchedule(Path file, PooledDrtEstimator estimator, List<TransitStopFacility[]> pairs)
			throws IOException {
		try (BufferedWriter writer = IOUtils.getBufferedWriter(file.toString())) {
			writer.write("from,to,group,period,wait_s,wait_level,wait_nObs,ride_s,rejection,rejection_level,"
					+ "rejection_nObs\n");
			for (TransitStopFacility[] pair : pairs) {
				String from = pair[0].getId().toString();
				String to = pair[1].getId().toString();
				String group = routingData.group(pair[0]);
				double freeFlow = routingData.freeFlow_s(pair[0], pair[1]);
				for (int period = 0; period < config.periodCount(); period++) {
					Estimate w = estimator.wait(group, period, from, to);
					Estimate r = estimator.rejection(group, period, from, to);
					writer.write(String.format(Locale.ROOT, "%s,%s,%s,%d,%.1f,%d,%d,%.1f,%.4f,%d,%d%n", from, to, group,
							period, w.value(), w.level().number, w.nObs(), estimator.rideTime(group, period, freeFlow),
							r.value(), r.level().number, r.nObs()));
				}
			}
		}
	}

	private void appendObservations(int iteration, int observations, long rejected, int incomplete, int outside,
			boolean frozen) {
		Path file = Path.of(output.getOutputFilename("drt_observations.csv"));
		try {
			boolean header = !Files.exists(file);
			try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND)) {
				if (header) {
					writer.write("iteration,observations,rejected,incomplete,outsideStops,frozen\n");
				}
				writer.write(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%s%n", iteration, observations, rejected,
						incomplete, outside, frozen));
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
