package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.ToyDrtPtScenario.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.events.Event;
import org.matsim.api.core.v01.events.PersonStuckEvent;
import org.matsim.api.core.v01.events.TransitDriverStartsEvent;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestScheduledEvent;
import org.matsim.core.router.RoutingModeMainModeIdentifier;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.io.IOUtils;

/**
 * Step 4 acceptance test: a small mobsim run through the real controller, the real DRT module and the DRT-in-PT modules.
 * Six agents each make one trip that only a DRT leg over the synthetic lines can serve in reasonable time.
 */
public class TestDrtPtMobsim {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void agentsRideTheDrtThroughSyntheticLinesAndTheMobsimNeverSeesThem() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 2, 900.0);
		List<Event> events = outcome.events;

		// --- the mobsim saw the DRT and not the synthetic lines
		long scheduled = events.stream().filter(e -> e instanceof PassengerRequestScheduledEvent).count();
		long pickedUp = events.stream().filter(e -> e instanceof PassengerPickedUpEvent).count();
		long droppedOff = events.stream().filter(e -> e instanceof PassengerDroppedOffEvent).count();
		long rejected = events.stream().filter(e -> e instanceof PassengerRequestRejectedEvent).count();
		assertEquals("DRT requests of the six agents", 6, scheduled + rejected);
		assertEquals(scheduled, pickedUp);
		assertEquals(scheduled, droppedOff);
		assertTrue("at least one ride, got " + scheduled, scheduled >= 1);

		for (Event event : events) {
			if (event instanceof TransitDriverStartsEvent starts) {
				assertFalse("the mobsim must never see a synthetic line: " + starts.getTransitRouteId(),
						SyntheticScheduleBuilder.SyntheticIds.isSynthetic(starts.getTransitRouteId()));
			}
		}
		assertEquals("nobody may get stuck", 0, events.stream().filter(e -> e instanceof PersonStuckEvent).count());

		// --- every leg of a pt trip with a drt leg carries the routing mode pt, the main mode is pt
		int tripsWithDrt = 0;
		for (Person person : outcome.scenario.getPopulation().getPersons().values()) {
			Plan plan = person.getSelectedPlan();
			for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(plan)) {
				List<Leg> legs = trip.getLegsOnly();
				if (legs.stream().anyMatch(l -> l.getMode().equals("drt"))) {
					tripsWithDrt++;
					for (Leg leg : legs) {
						assertEquals("leg " + leg.getMode() + " of " + person.getId(), "pt",
								TripStructureUtils.getRoutingMode(leg));
					}
					List<PlanElement> elements = new ArrayList<>(trip.getTripElements());
					assertEquals("pt", new RoutingModeMainModeIdentifier().identifyMainMode(elements));
				}
			}
		}
		assertEquals("all six trips use the DRT", 6, tripsWithDrt);

		// R4: the identifier bound in the simulation, not only the class under test
		assertEquals(RoutingModeMainModeIdentifier.class, outcome.mainModeIdentifierClass);

		// the analysis outputs (trips csv, modestats) label a DRT-only trip as pt too, not as drt
		assertEquals(RoutingModeMainModeIdentifier.class, outcome.analysisMainModeIdentifierClass);
		// the trips csv of iteration 0 (the compression suffix follows the config, .zst by default)
		Path trips;
		try (var files = Files.list(outcome.output.resolve("ITERS/it.0"))) {
			trips = files.filter(f -> f.getFileName().toString().startsWith("0.trips.csv")).findFirst().orElseThrow();
		}
		try (BufferedReader reader = IOUtils.getBufferedReader(trips.toString())) {
			List<String> header = Arrays.asList(reader.readLine().split(";"));
			int mainMode = header.indexOf("main_mode");
			int modes = header.indexOf("modes");
			int drtTrips = 0;
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				String[] row = line.split(";", -1);
				if (Arrays.asList(row[modes].split("-")).contains("drt")) {
					drtTrips++;
					assertEquals("main_mode of " + row[header.indexOf("trip_id")], "pt", row[mainMode]);
				}
			}
			assertEquals("all six trips use the DRT", 6, drtTrips);
		}

		// --- the diagnostics
		Path utilisation = outcome.output.resolve("drt_utilisation.csv");
		assertTrue(Files.exists(utilisation));
		String row = Files.readAllLines(utilisation).get(1);
		assertTrue(row, row.startsWith("0,6,"));
		assertTrue(row, row.endsWith(",0")); // stuck agents
		assertTrue(Files.exists(outcome.output.resolve("drt_routing_rebuild.csv")));
		assertTrue(Files.readAllLines(outcome.output.resolve("drt_rejections.csv")).get(1).startsWith("0,"));

		System.out.println("TEST RESULT requests=" + (scheduled + rejected) + " scheduled=" + scheduled + " rejected=" + rejected
				+ " utilisation row: " + row);
	}
}
