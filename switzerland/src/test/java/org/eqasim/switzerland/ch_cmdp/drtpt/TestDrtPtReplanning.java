package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.ToyDrtPtScenario.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.events.PersonStuckEvent;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.router.RoutingModeMainModeIdentifier;
import org.matsim.core.router.TripStructureUtils;

/**
 * Does MATSim accept drt legs inside pt trips when replanning runs (ReRoute, ChangeSingleTripMode, SelectExpBeta), without any
 * intermodal configuration? Four iterations on the toy scenario, with the plans of all iterations checked.
 */
public class TestDrtPtReplanning {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void replanningHandlesDrtLegsInsidePtTrips() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 3, 900.0, true, 2, 3, true);

		assertEquals("nobody may get stuck in any iteration", 0,
				outcome.events.stream().filter(e -> e instanceof PersonStuckEvent).count());
		assertEquals("four iterations of utilisation rows plus header", 5,
				Files.readAllLines(outcome.output.resolve("drt_utilisation.csv")).size());

		int plans = 0;
		int ptTripsWithDrt = 0;
		int otherTrips = 0;
		for (Person person : outcome.scenario.getPopulation().getPersons().values()) {
			for (Plan plan : person.getPlans()) {
				plans++;
				for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(plan)) {
					assertFalse("stale route left in a plan of " + person.getId(),
							DrtPtStartupReroute.referencesRemovedRoute(trip, outcome.scenario));
					List<Leg> legs = trip.getLegsOnly();
					for (Leg leg : legs) {
						assertFalse("a mobsim plan must not contain a synthetic route",
								leg.getRoute() instanceof org.matsim.pt.routes.TransitPassengerRoute route
										&& SyntheticScheduleBuilder.SyntheticIds.isSynthetic(route.getRouteId()));
					}
					if (legs.stream().anyMatch(l -> l.getMode().equals("drt"))) {
						ptTripsWithDrt++;
						for (Leg leg : legs) {
							assertEquals("pt", TripStructureUtils.getRoutingMode(leg));
						}
						List<PlanElement> elements = new ArrayList<>(trip.getTripElements());
						assertEquals("pt", new RoutingModeMainModeIdentifier().identifyMainMode(elements));
					} else {
						otherTrips++;
					}
				}
			}
		}
		assertTrue("some plan must contain a pt trip with a drt leg", ptTripsWithDrt > 0);
		System.out.println("TEST RESULT replanning: plans=" + plans + " ptTripsWithDrt=" + ptTripsWithDrt + " otherTrips="
				+ otherTrips);
	}
}
