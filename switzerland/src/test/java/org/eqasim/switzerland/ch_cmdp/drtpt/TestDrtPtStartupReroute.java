package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.ToyDrtPtScenario.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/** Step 3c: the start-up reroute touches exactly the trips on removed routes. */
public class TestDrtPtStartupReroute {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void tripsOnRemovedLinesAreReroutedAndNothingElse() throws Exception {
		// 6 agents, the first 4 come with a PT route on a line that the mobsim schedule does not have
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 2, 900.0, true, 4);

		// no plan references a route that is not in the mobsim schedule
		int tripsWithDrt = 0;
		for (Person person : outcome.scenario.getPopulation().getPersons().values()) {
			for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(person.getSelectedPlan())) {
				assertFalse("plan of " + person.getId() + " still references a removed route",
						DrtPtStartupReroute.referencesRemovedRoute(trip, outcome.scenario));
				if (trip.getLegsOnly().stream().anyMatch(l -> l.getMode().equals("drt"))) {
					tripsWithDrt++;
				}
			}
		}
		assertEquals(6, tripsWithDrt);

		// the report: 4 rerouted, all 4 contain a drt leg; the two routeless trips are not counted (MATSim routes them)
		List<String> lines = Files.readAllLines(outcome.output.resolve("drt_startup_reroute.csv"));
		assertEquals("plans_checked,trips_rerouted,trips_with_drt,trips_without_drt", lines.get(0));
		assertEquals("6,4,4,0", lines.get(1));
		System.out.println("TEST RESULT startup reroute: " + lines.get(1));
	}

	@Test
	public void aRouteInTheScheduleIsNotAReference() {
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		var factory = scenario.getTransitSchedule().getFactory();
		TransitLine line = factory.createTransitLine(Id.create("kept", TransitLine.class));
		line.addRoute(factory.createTransitRoute(Id.create("kept_r", TransitRoute.class), null, List.of(), "bus"));
		scenario.getTransitSchedule().addTransitLine(line);

		TripStructureUtils.Trip kept = trip(scenario, "kept", "kept_r");
		TripStructureUtils.Trip wrongRoute = trip(scenario, "kept", "gone_r");
		TripStructureUtils.Trip wrongLine = trip(scenario, "gone", "kept_r");
		assertFalse(DrtPtStartupReroute.referencesRemovedRoute(kept, scenario));
		assertTrue(DrtPtStartupReroute.referencesRemovedRoute(wrongRoute, scenario));
		assertTrue(DrtPtStartupReroute.referencesRemovedRoute(wrongLine, scenario));
	}

	private static TripStructureUtils.Trip trip(Scenario scenario, String line, String route) {
		var plan = PopulationUtils.createPlan();
		var home = PopulationUtils.createActivityFromLinkId("home", Id.createLinkId("a"));
		var work = PopulationUtils.createActivityFromLinkId("work", Id.createLinkId("b"));
		Leg leg = PopulationUtils.createLeg("pt");
		leg.setRoute(new DefaultTransitPassengerRoute(Id.createLinkId("a"), Id.createLinkId("b"),
				Id.create("s1", TransitStopFacility.class), Id.create("s2", TransitStopFacility.class),
				Id.create(line, TransitLine.class), Id.create(route, TransitRoute.class)));
		plan.addActivity(home);
		plan.addLeg(leg);
		plan.addActivity(work);
		return TripStructureUtils.getTrips(plan).get(0);
	}
}
