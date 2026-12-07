package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.ToyDrtPtScenario.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.Event;
import org.matsim.api.core.v01.events.PersonArrivalEvent;
import org.matsim.api.core.v01.events.PersonDepartureEvent;
import org.matsim.api.core.v01.events.PersonStuckEvent;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestScheduledEvent;
import org.matsim.core.router.TripStructureUtils;

/**
 * Step 5 acceptance test: teleport on rejection. One vehicle and a maximum wait of 70 s (just above the stop duration, the minimum DRT accepts) force rejections. A rejected agent is
 * not stuck: they execute the leg as a teleported leg of mode drt_rejected, arrive, and the rejection is counted.
 */
public class TestDrtPtRejection {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void rejectedAgentsAreTeleportedCountedAndNeverStuck() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 1, 70.0);
		List<Event> events = outcome.events;

		long scheduled = events.stream().filter(e -> e instanceof PassengerRequestScheduledEvent).count();
		long rejected = events.stream().filter(e -> e instanceof PassengerRequestRejectedEvent).count();
		assertEquals(6, scheduled + rejected);
		assertTrue("the setup must force rejections, got " + rejected, rejected >= 3);

		// the assertion of the spec: zero stuck agents
		assertEquals("no agent may get stuck because of a rejection", 0,
				events.stream().filter(e -> e instanceof PersonStuckEvent).count());

		// every agent gets to work: the rejected ones through a drt_rejected leg
		long arrivedAtWork = events.stream().filter(e -> e instanceof ActivityStartEvent a && a.getActType().equals("work")).count();
		assertEquals("all six agents arrive", 6, arrivedAtWork);
		long rejectedArrivals = events.stream()
				.filter(e -> e instanceof PersonArrivalEvent a && a.getLegMode().equals("drt_rejected")).count();
		assertEquals("one drt_rejected arrival per rejection", rejected, rejectedArrivals);

		// the teleport takes factor * unshared ride time + fixed seconds (the leg records it), plus at most a few seconds
		// until the rejection is handled in the next time step
		DrtPtConfigGroup config = new DrtPtConfigGroup();
		for (Person person : outcome.scenario.getPopulation().getPersons().values()) {
			for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(person.getSelectedPlan())) {
				for (Leg leg : trip.getLegsOnly()) {
					if (leg.getMode().equals("drt_rejected")) {
						double travelTime = leg.getTravelTime().seconds();
						assertTrue("fallback time " + travelTime, travelTime > config.rejectionFixedSeconds);
						assertEquals(true, leg.getAttributes().getAttribute("drtpt.rejected"));
						assertEquals("pt", TripStructureUtils.getRoutingMode(leg)); // still a pt trip
						Id<Person> id = person.getId();
						double departure = events.stream().filter(e -> e instanceof PersonDepartureEvent d && d.getPersonId().equals(id)
								&& d.getLegMode().equals("drt")).mapToDouble(Event::getTime).findFirst().orElseThrow();
						double arrival = events.stream().filter(e -> e instanceof PersonArrivalEvent a && a.getPersonId().equals(id)
								&& a.getLegMode().equals("drt_rejected")).mapToDouble(Event::getTime).findFirst().orElseThrow();
						assertTrue("took " + (arrival - departure) + " s, expected " + travelTime,
								arrival - departure >= travelTime - 1e-6 && arrival - departure <= travelTime + 10.0);
					}
				}
			}
		}

		// the counts: file, events and utilisation agree
		List<String> lines = Files.readAllLines(outcome.output.resolve("drt_rejections.csv"));
		assertEquals("iteration,group,period,distanceClass,requests,rejections,rate", lines.get(0));
		String total = lines.stream().filter(l -> l.startsWith("0,all,")).findFirst().orElseThrow();
		String[] parts = total.split(",");
		assertEquals(6, Long.parseLong(parts[4]));
		assertEquals(rejected, Long.parseLong(parts[5]));

		long cells = 0;
		long rejectionsInCells = 0;
		for (String line : lines.subList(1, lines.size())) {
			if (!line.startsWith("0,all,")) {
				cells++;
				rejectionsInCells += Long.parseLong(line.split(",")[5]);
				assertTrue(line, line.startsWith("0,town,") || line.startsWith("0,corridor,"));
			}
		}
		assertTrue(cells >= 1);
		assertEquals(rejected, rejectionsInCells);

		String utilisation = Files.readAllLines(outcome.output.resolve("drt_utilisation.csv")).get(1);
		String[] u = utilisation.split(",");
		assertEquals(rejected, Long.parseLong(u[3])); // rejected
		assertEquals(0, Long.parseLong(u[u.length - 1])); // stuck agents

		System.out.println("TEST RESULT rejection: requests=6 scheduled=" + scheduled + " rejected=" + rejected + " " + total);
	}

	/** The control: without the fallback MATSim leaves every rejected agent stuck, so the assertion above is not empty. */
	@Test
	public void withoutTheFallbackEveryRejectedAgentIsStuck() throws Exception {
		Outcome outcome = ToyDrtPtScenario.run(folder.getRoot().toPath(), 6, 1, 70.0, false);
		long rejected = outcome.events.stream().filter(e -> e instanceof PassengerRequestRejectedEvent).count();
		long stuck = outcome.events.stream().filter(e -> e instanceof PersonStuckEvent).count();
		assertTrue(rejected >= 3);
		assertEquals("the default engine aborts every rejected agent", rejected, stuck);
		assertEquals(0, outcome.events.stream()
				.filter(e -> e instanceof PersonArrivalEvent a && a.getLegMode().equals("drt_rejected")).count());
	}
}
