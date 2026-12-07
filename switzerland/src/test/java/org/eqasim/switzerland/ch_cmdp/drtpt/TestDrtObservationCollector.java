package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Observation;
import org.junit.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;

public class TestDrtObservationCollector {
	private static final String MODE = DrtPtConfigGroup.DRT_MODE;
	private final Id<Link> a = Id.createLinkId("a");
	private final Id<Link> b = Id.createLinkId("b");
	private final Id<Link> c = Id.createLinkId("c");
	private final Id<Link> notAStop = Id.createLinkId("x");
	private final Id<DvrpVehicle> vehicle = Id.create("v", DvrpVehicle.class);

	private DrtObservationCollector collector() {
		DrtPtConfigGroup config = new DrtPtConfigGroup();
		config.periodBoundaries = "30600,45000,59400"; // periods: before 8:30, to 12:30, to 16:30, after
		return new DrtObservationCollector(MODE, config,
				Map.of(a, "stopA", b, "stopB", c, "stopC"),
				Map.of(a, DrtStopGroups.TOWN, b, DrtStopGroups.TOWN, c, DrtStopGroups.CORRIDOR),
				(from, to) -> from.equals(a) && to.equals(b) ? 300.0 : 600.0);
	}

	private void submit(DrtObservationCollector collector, String request, double time, Id<Link> from, Id<Link> to) {
		collector.handleEvent(new DrtRequestSubmittedEvent(time, MODE, Id.create(request, Request.class),
				List.of(Id.createPersonId("p_" + request)), from, to, 250.0, 2000.0, time, time + 900.0, time + 2000.0,
				Double.POSITIVE_INFINITY, null, "1"));
	}

	private void pickUp(DrtObservationCollector collector, String request, double time) {
		collector.handleEvent(new PassengerPickedUpEvent(time, MODE, Id.create(request, Request.class),
				Id.createPersonId("p_" + request), vehicle));
	}

	private void dropOff(DrtObservationCollector collector, String request, double time) {
		collector.handleEvent(new PassengerDroppedOffEvent(time, MODE, Id.create(request, Request.class),
				Id.createPersonId("p_" + request), vehicle));
	}

	private void reject(DrtObservationCollector collector, String request, double time) {
		collector.handleEvent(new PassengerRequestRejectedEvent(time, MODE, Id.create(request, Request.class),
				List.<Id<Person>> of(Id.createPersonId("p_" + request)), "no_insertion_found"));
	}

	@Test
	public void aServedRequestGivesWaitRideFreeFlowStopsGroupAndPeriod() {
		DrtObservationCollector collector = collector();
		submit(collector, "r1", 28000.0, a, b); // period 0
		pickUp(collector, "r1", 28400.0);
		dropOff(collector, "r1", 28900.0);

		List<Observation> observations = collector.observations();
		assertEquals(1, observations.size());
		Observation o = observations.get(0);
		assertEquals(DrtStopGroups.TOWN, o.originGroup());
		assertEquals(0, o.period());
		assertEquals("stopA", o.fromStop());
		assertEquals("stopB", o.toStop());
		assertEquals(400.0, o.wait_s(), 1e-9);
		assertEquals(500.0, o.ride_s(), 1e-9);
		assertEquals(300.0, o.freeFlow_s(), 1e-9);
		assertFalse(o.rejected());
	}

	@Test
	public void theGroupIsTheOneOfTheOriginStopAndThePeriodTheOneOfTheSubmission() {
		DrtObservationCollector collector = collector();
		submit(collector, "r1", 50000.0, c, a); // corridor origin, period 2
		pickUp(collector, "r1", 50100.0);
		dropOff(collector, "r1", 51000.0);

		Observation o = collector.observations().get(0);
		assertEquals(DrtStopGroups.CORRIDOR, o.originGroup());
		assertEquals(2, o.period());
		assertEquals(600.0, o.freeFlow_s(), 1e-9);
	}

	@Test
	public void aRejectedRequestIsAnObservationMarkedRejected() {
		DrtObservationCollector collector = collector();
		submit(collector, "r1", 40000.0, a, b);
		reject(collector, "r1", 40000.0);

		List<Observation> observations = collector.observations();
		assertEquals(1, observations.size());
		assertTrue(observations.get(0).rejected());
		assertEquals(1, observations.get(0).period());
		assertEquals(0, collector.incompleteRequests());
	}

	@Test
	public void unfinishedRequestsAndRequestsOutsideTheStopsAreLeftOutAndCounted() {
		DrtObservationCollector collector = collector();
		submit(collector, "waiting", 30000.0, a, b); // never picked up
		submit(collector, "onboard", 30000.0, a, b); // picked up, never dropped off
		pickUp(collector, "onboard", 30100.0);
		submit(collector, "elsewhere", 30000.0, notAStop, b); // not a DRT stop
		pickUp(collector, "elsewhere", 30100.0);
		dropOff(collector, "elsewhere", 30500.0);

		assertEquals(0, collector.observations().size());
		assertEquals(2, collector.incompleteRequests());
		assertEquals(1, collector.requestsOutsideStops());
	}

	@Test
	public void otherModesAreIgnoredAndResetStartsAnEmptyIteration() {
		DrtObservationCollector collector = collector();
		collector.handleEvent(new DrtRequestSubmittedEvent(30000.0, "taxi", Id.create("t", Request.class),
				List.of(Id.createPersonId("p")), a, b, 250.0, 2000.0, 30000.0, 30900.0, 32000.0, Double.POSITIVE_INFINITY,
				null, "1"));
		assertEquals(0, collector.observations().size());
		assertEquals(0, collector.incompleteRequests());

		submit(collector, "r1", 28000.0, a, b);
		pickUp(collector, "r1", 28400.0);
		dropOff(collector, "r1", 28900.0);
		assertEquals(1, collector.observations().size());

		collector.reset(1);
		assertEquals(0, collector.observations().size());
	}
}
