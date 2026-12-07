package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.DrtUtilisationHandler.Utilisation;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestScheduledEvent;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEvent;

public class TestDrtUtilisationHandler {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private static final String MODE = "drt";
	private final Id<DvrpVehicle> vehicleA = Id.create("A", DvrpVehicle.class);
	private final Id<Request> r1 = Id.create("r1", Request.class);
	private final Id<Request> r2 = Id.create("r2", Request.class);
	private final Id<Request> r3 = Id.create("r3", Request.class);

	private List<Id<Person>> person(String id) {
		return List.of(Id.createPersonId(id));
	}

	private void request(DrtUtilisationHandler handler, Id<Request> id, String person, double submitted, double scheduled,
			double pickedUp, double droppedOff) {
		handler.handleEvent(new PassengerWaitingEvent(submitted, MODE, id, person(person)));
		handler.handleEvent(new PassengerRequestScheduledEvent(scheduled, MODE, id, person(person), vehicleA, pickedUp,
				droppedOff));
		handler.handleEvent(new PassengerPickedUpEvent(pickedUp, MODE, id, Id.createPersonId(person), vehicleA));
		handler.handleEvent(new PassengerDroppedOffEvent(droppedOff, MODE, id, Id.createPersonId(person), vehicleA));
	}

	/**
	 * Two vehicles with 10000 s of service each. On vehicle A two passengers are pooled: r1 is assigned at 100 s, picked
	 * up at 400 s and dropped off at 900 s, r2 is assigned at 200 s, picked up at 500 s and dropped off at 1000 s. One
	 * request is rejected.
	 */
	private Utilisation pooledDay() {
		DrtUtilisationHandler handler = new DrtUtilisationHandler();
		// events come in time order in a simulation, the order of the calls here is by event time as well
		handler.handleEvent(new PassengerWaitingEvent(100.0, MODE, r1, person("p1")));
		handler.handleEvent(new PassengerRequestScheduledEvent(100.0, MODE, r1, person("p1"), vehicleA, 400.0, 900.0));
		handler.handleEvent(new PassengerWaitingEvent(200.0, MODE, r2, person("p2")));
		handler.handleEvent(new PassengerRequestScheduledEvent(200.0, MODE, r2, person("p2"), vehicleA, 500.0, 1000.0));
		handler.handleEvent(new PassengerWaitingEvent(300.0, MODE, r3, person("p3")));
		handler.handleEvent(new PassengerRequestRejectedEvent(300.0, MODE, r3, person("p3"), "no vehicle"));
		handler.handleEvent(new PassengerPickedUpEvent(400.0, MODE, r1, Id.createPersonId("p1"), vehicleA));
		handler.handleEvent(new PassengerPickedUpEvent(500.0, MODE, r2, Id.createPersonId("p2"), vehicleA));
		handler.handleEvent(new PassengerDroppedOffEvent(900.0, MODE, r1, Id.createPersonId("p1"), vehicleA));
		handler.handleEvent(new PassengerDroppedOffEvent(1000.0, MODE, r2, Id.createPersonId("p2"), vehicleA));
		return handler.summarize(2, 20000.0, 10000.0);
	}

	@Test
	public void countsRequestsRejectionsAndRides() {
		Utilisation u = pooledDay();
		assertEquals(3, u.requests());
		assertEquals(2, u.accepted());
		assertEquals(1, u.rejected());
		assertEquals(2, u.rides());
		assertEquals(2, u.vehicles());
		assertEquals(1.5, u.requestsPerVehicle(), 1e-12);
		assertEquals(20000.0 / 3600.0, u.serviceHours(), 1e-9);
	}

	@Test
	public void occupancyIsMeasuredWhileAPassengerIsOnBoard() {
		Utilisation u = pooledDay();
		// on board from 400 s to 1000 s = 600 s; 1 passenger for 200 s, 2 for 400 s => 1000 passenger-seconds
		assertEquals(600.0 / 3600.0, u.occupiedHours(), 1e-9);
		assertEquals(600.0 / 20000.0, u.vehicleUtilisation(), 1e-12);
		assertEquals(1000.0 / 600.0, u.meanOccupancyWhenOccupied(), 1e-9);
	}

	@Test
	public void idleShareIsTheTimeWithoutAnAssignedUnfinishedPassenger() {
		Utilisation u = pooledDay();
		// committed: [100, 900] united with [200, 1000] = [100, 1000] = 900 s of 20000 s
		assertEquals(900.0 / 20000.0, u.committedShare(), 1e-12);
		assertEquals(1.0 - 900.0 / 20000.0, u.idleShare(), 1e-12);
	}

	@Test
	public void meanWaitIsFromWaitingToPickUp() {
		// r1 waits 100 -> 400, r2 waits 200 -> 500
		assertEquals(300.0, pooledDay().meanWait_s(), 1e-9);
	}

	@Test
	public void aFleetWithoutRequestsIsFullyIdle() {
		DrtUtilisationHandler handler = new DrtUtilisationHandler();
		Utilisation u = handler.summarize(3, 3 * 53640.0, 75240.0);
		assertEquals(0, u.requests());
		assertEquals(1.0, u.idleShare(), 1e-12);
		assertEquals(0.0, u.vehicleUtilisation(), 1e-12);
		assertEquals(0.0, u.meanOccupancyWhenOccupied(), 1e-12);
		assertTrue(Double.isNaN(u.meanWait_s()));
	}

	@Test
	public void anUnfinishedAssignmentIsClosedAtTheEndOfTheDay() {
		DrtUtilisationHandler handler = new DrtUtilisationHandler();
		handler.handleEvent(new PassengerRequestScheduledEvent(9000.0, MODE, r1, person("p1"), vehicleA, 9500.0, 9900.0));
		handler.handleEvent(new PassengerPickedUpEvent(9500.0, MODE, r1, Id.createPersonId("p1"), vehicleA));
		Utilisation u = handler.summarize(1, 10000.0, 10000.0);
		// assigned from 9000 s and on board from 9500 s until the end of the day at 10000 s
		assertEquals(0.1, u.committedShare(), 1e-12);
		assertEquals(500.0 / 3600.0, u.occupiedHours(), 1e-9);
	}

	@Test
	public void otherModesAreIgnoredAndResetStartsANewIteration() {
		DrtUtilisationHandler handler = new DrtUtilisationHandler();
		handler.handleEvent(new PassengerRequestRejectedEvent(1.0, "other_mode", r1, person("p1"), "x"));
		assertEquals(0, handler.summarize(1, 1000.0, 1000.0).requests());

		request(handler, r1, "p1", 10.0, 10.0, 50.0, 100.0);
		assertEquals(1, handler.summarize(1, 1000.0, 1000.0).rides());
		handler.reset(1);
		assertEquals(0, handler.summarize(1, 1000.0, 1000.0).rides());
	}

	@Test
	public void rowsAreAppendedWithAHeader() throws IOException {
		Path file = folder.getRoot().toPath().resolve("drt_utilisation.csv");
		DrtUtilisationHandler.appendRow(file, 0, pooledDay());
		DrtUtilisationHandler.appendRow(file, 1, pooledDay());
		List<String> lines = Files.readAllLines(file);
		assertEquals(3, lines.size());
		assertTrue(lines.get(0).startsWith("iteration,requests,accepted,rejected,rides,vehicles"));
		assertTrue(lines.get(0).contains("idle_share"));
		assertTrue(lines.get(1).startsWith("0,3,2,1,2,2,"));
		assertTrue(lines.get(2).startsWith("1,3,2,1,2,2,"));
	}
}
