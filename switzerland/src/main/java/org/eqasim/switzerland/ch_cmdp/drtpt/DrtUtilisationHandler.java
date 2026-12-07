package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.PersonStuckEvent;
import org.matsim.api.core.v01.events.handler.PersonStuckEventHandler;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestScheduledEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestScheduledEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEvent;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEventHandler;

/**
 * Per-iteration utilisation diagnostic of the DRT fleet (requests per day, occupancy, idle share), from the DVRP
 * passenger events of the {@code drt} mode.
 *
 * <p>Definitions, so that the numbers cannot be misread:
 * <ul>
 * <li><b>requests</b>: accepted (scheduled) plus rejected requests;</li>
 * <li><b>occupied</b>: time with at least one passenger on board; <b>vehicle utilisation</b> = occupied time over
 * the fleet's service time; <b>mean occupancy</b> = passenger-seconds over occupied seconds;</li>
 * <li><b>committed</b>: from the moment a request is assigned to a vehicle until that request is dropped off (the
 * union over the requests of a vehicle); <b>idle share</b> = 1 - committed time over service time, the share of
 * the service time in which no vehicle had an assigned, unfinished passenger.</li>
 * </ul>
 */
public class DrtUtilisationHandler implements PassengerWaitingEventHandler, PassengerRequestScheduledEventHandler,
		PassengerRequestRejectedEventHandler, PassengerPickedUpEventHandler, PassengerDroppedOffEventHandler,
		PersonStuckEventHandler {

	/** What one iteration looked like. */
	public record Utilisation(int requests, int accepted, int rejected, int rides, int vehicles, double serviceHours,
			double occupiedHours, double vehicleUtilisation, double meanOccupancyWhenOccupied, double committedShare,
			double idleShare, double requestsPerVehicle, double meanWait_s, int stuckAgents) {
	}

	private final String mode;

	private final Map<Id<Request>, Double> waitingSince = new HashMap<>();
	private final Map<Id<Request>, Double> scheduledAt = new HashMap<>();
	private final Map<Id<Request>, Id<DvrpVehicle>> vehicleOfRequest = new HashMap<>();
	private final Map<Id<DvrpVehicle>, List<double[]>> committed = new HashMap<>();
	private final Map<Id<DvrpVehicle>, double[]> onboard = new HashMap<>(); // {count, lastTime, occupiedSec, paxSec}
	private final List<Double> waits = new ArrayList<>();
	private int accepted;
	private int rejected;
	private int rides;
	private int stuck;

	public DrtUtilisationHandler() {
		this(DrtPtConfigGroup.DRT_MODE);
	}

	public DrtUtilisationHandler(String mode) {
		this.mode = mode;
	}

	@Override
	public void reset(int iteration) {
		waitingSince.clear();
		scheduledAt.clear();
		vehicleOfRequest.clear();
		committed.clear();
		onboard.clear();
		waits.clear();
		accepted = 0;
		rejected = 0;
		rides = 0;
		stuck = 0;
	}

	/** Persons (not transit drivers) that got stuck, for whatever reason, for example waiting for PT at the end of the day. */
	@Override
	public void handleEvent(PersonStuckEvent event) {
		// transit drivers still on the road at the end of the simulated day are reported as stuck by MATSim: not a DRT issue
		if (!event.getPersonId().toString().startsWith("pt_")) {
			stuck++;
		}
	}

	@Override
	public void handleEvent(PassengerWaitingEvent event) {
		if (mode.equals(event.getMode())) {
			waitingSince.put(event.getRequestId(), event.getTime());
		}
	}

	@Override
	public void handleEvent(PassengerRequestScheduledEvent event) {
		if (mode.equals(event.getMode())) {
			accepted++;
			scheduledAt.put(event.getRequestId(), event.getTime());
			vehicleOfRequest.put(event.getRequestId(), event.getVehicleId());
		}
	}

	@Override
	public void handleEvent(PassengerRequestRejectedEvent event) {
		if (mode.equals(event.getMode())) {
			rejected++;
		}
	}

	@Override
	public void handleEvent(PassengerPickedUpEvent event) {
		if (!mode.equals(event.getMode())) {
			return;
		}
		Double since = waitingSince.get(event.getRequestId());
		if (since != null) {
			waits.add(event.getTime() - since);
		}
		double[] state = onboard.computeIfAbsent(event.getVehicleId(), k -> new double[4]);
		advance(state, event.getTime());
		state[0]++;
	}

	@Override
	public void handleEvent(PassengerDroppedOffEvent event) {
		if (!mode.equals(event.getMode())) {
			return;
		}
		rides++;
		double[] state = onboard.computeIfAbsent(event.getVehicleId(), k -> new double[4]);
		advance(state, event.getTime());
		state[0] = Math.max(0.0, state[0] - 1.0);

		Double start = scheduledAt.remove(event.getRequestId());
		Id<DvrpVehicle> vehicle = vehicleOfRequest.remove(event.getRequestId());
		if (start != null && vehicle != null) {
			committed.computeIfAbsent(vehicle, k -> new ArrayList<>()).add(new double[] { start, event.getTime() });
		}
	}

	private static void advance(double[] state, double time) {
		double dt = Math.max(0.0, time - state[1]);
		if (state[0] > 0.0) {
			state[2] += dt;
			state[3] += dt * state[0];
		}
		state[1] = time;
	}

	/**
	 * The metrics of the iteration. Requests that are still assigned at the end are closed at {@code endOfDay}.
	 *
	 * @param vehicles       number of vehicles of the fleet
	 * @param serviceSeconds sum of the service times of all vehicles in seconds
	 * @param endOfDay       time at which open assignments and open occupancy end
	 */
	public Utilisation summarize(int vehicles, double serviceSeconds, double endOfDay) {
		for (double[] state : onboard.values()) {
			advance(state, endOfDay);
		}
		for (Map.Entry<Id<Request>, Double> open : scheduledAt.entrySet()) {
			Id<DvrpVehicle> vehicle = vehicleOfRequest.get(open.getKey());
			if (vehicle != null) {
				committed.computeIfAbsent(vehicle, k -> new ArrayList<>()).add(new double[] { open.getValue(), endOfDay });
			}
		}

		double occupied = 0.0;
		double paxSeconds = 0.0;
		for (double[] state : onboard.values()) {
			occupied += state[2];
			paxSeconds += state[3];
		}

		double committedSeconds = 0.0;
		for (List<double[]> intervals : committed.values()) {
			intervals.sort((a, b) -> Double.compare(a[0], b[0]));
			double start = Double.NaN;
			double end = Double.NaN;
			for (double[] interval : intervals) {
				if (Double.isNaN(start)) {
					start = interval[0];
					end = interval[1];
				} else if (interval[0] <= end) {
					end = Math.max(end, interval[1]);
				} else {
					committedSeconds += end - start;
					start = interval[0];
					end = interval[1];
				}
			}
			if (!Double.isNaN(start)) {
				committedSeconds += end - start;
			}
		}

		int requests = accepted + rejected;
		double service = Math.max(serviceSeconds, 1e-9);
		double committedShare = Math.min(1.0, committedSeconds / service);
		return new Utilisation(requests, accepted, rejected, rides, vehicles, serviceSeconds / 3600.0,
				occupied / 3600.0, occupied / service, occupied > 0.0 ? paxSeconds / occupied : 0.0, committedShare,
				1.0 - committedShare, vehicles > 0 ? (double) requests / vehicles : 0.0,
				waits.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN), stuck);
	}

	/** Appends one row per iteration, writes the header first. */
	public static void appendRow(Path file, int iteration, Utilisation u) throws IOException {
		boolean header = !Files.exists(file);
		try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				StandardOpenOption.APPEND)) {
			if (header) {
				writer.write("iteration,requests,accepted,rejected,rides,vehicles,service_hours,occupied_hours,"
						+ "vehicle_utilisation,mean_occupancy_when_occupied,committed_share,idle_share,"
						+ "requests_per_vehicle,mean_wait_s,stuck_agents\n");
			}
			writer.write(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%d,%.3f,%.3f,%.4f,%.3f,%.4f,%.4f,%.2f,%.1f,%d%n",
					iteration, u.requests(), u.accepted(), u.rejected(), u.rides(), u.vehicles(), u.serviceHours(),
					u.occupiedHours(), u.vehicleUtilisation(), u.meanOccupancyWhenOccupied(), u.committedShare(),
					u.idleShare(), u.requestsPerVehicle(), u.meanWait_s(), u.stuckAgents()));
		}
	}
}
