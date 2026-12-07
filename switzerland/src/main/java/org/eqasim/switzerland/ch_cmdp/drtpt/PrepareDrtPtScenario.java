package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleSpecification;
import org.matsim.contrib.dvrp.fleet.FleetWriter;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.CommandLine.ConfigurationException;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitScheduleWriter;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.vehicles.MatsimVehicleReader;
import org.matsim.vehicles.MatsimVehicleWriter;
import org.matsim.vehicles.Vehicles;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.ConfigUtils;

/**
 * Step 1 of the DRT-in-PT spec: writes a <em>new</em> set of inputs in which the
 * lines that DRT replaces are removed from the schedule that goes to the mobsim,
 * while all their stop facilities are kept (so links and transfers stay valid).
 * Never overwrites the input files of the baseline scenario.
 *
 * <p>Lines are matched on the transit line <em>name</em> (for example "533"), not
 * on the id, because the ids in the Fribourg schedule look like "92-533-j26-1".
 *
 * <p>Outputs in {@code --output-dir}:
 * <ul>
 * <li>{@code <prefix>transit_schedule.xml.gz} and {@code <prefix>transit_vehicles.xml.gz}</li>
 * <li>{@code <prefix>fleet.xml.gz}: the DRT fleet</li>
 * <li>{@code former_stops_by_name.csv}: the former stops grouped by name (superseded by the
 * location-based {@code stop_groups.csv} of {@link GenerateDrtStops})</li>
 * <li>{@code removed_transfer_times.csv}: transfer relations taken out of the schedule</li>
 * <li>{@code removed_lines.csv}: what was removed</li>
 * </ul>
 */
public class PrepareDrtPtScenario {
	private static final Logger LOG = LogManager.getLogger(PrepareDrtPtScenario.class);

	public static final String GROUP_TOWN = "town";
	public static final String GROUP_CORRIDOR = "corridor";

	/** What was removed from the schedule, collected before the removal. */
	public static class RemovedLines {
		public final Set<Id<TransitLine>> lineIds = new LinkedHashSet<>();
		public final Set<Id<org.matsim.vehicles.Vehicle>> vehicleIds = new LinkedHashSet<>();
		/** Facilities served by the removed lines, in order of first appearance. Kept in the schedule. */
		public final Map<Id<TransitStopFacility>, TransitStopFacility> stopFacilities = new LinkedHashMap<>();
		/** Earliest departure and latest arrival of any removed route, in seconds. */
		public double firstDeparture = Double.POSITIVE_INFINITY;
		public double lastArrival = Double.NEGATIVE_INFINITY;
		/** All departure times of the removed lines, the supply that the coarse periods are derived from. */
		public final List<Double> departureTimes = new ArrayList<>();
		/**
		 * Minimal transfer times taken out of the schedule because they touch a stop that no
		 * remaining route serves. SwissRailRaptor fails on such relations (its stop index only
		 * contains served stops). The routing copy re-adds them, because the synthetic lines serve
		 * these stops again.
		 */
		public final List<TransferTime> transferTimes = new ArrayList<>();
	}

	/** One minimal transfer time relation of the schedule. */
	public record TransferTime(Id<TransitStopFacility> from, Id<TransitStopFacility> to, double seconds) {
	}

	/**
	 * Removes all transit lines whose name is in {@code lineNames}, together with their
	 * transit vehicles, but keeps every stop facility. Vehicles that are still used by
	 * a remaining line are kept.
	 */
	public static RemovedLines removeLines(TransitSchedule schedule, Vehicles transitVehicles, Set<String> lineNames) {
		RemovedLines removed = new RemovedLines();

		List<TransitLine> toRemove = schedule.getTransitLines().values().stream()
				.filter(line -> lineNames.contains(line.getName())).collect(Collectors.toList());

		Set<String> found = toRemove.stream().map(TransitLine::getName).collect(Collectors.toSet());
		for (String name : lineNames) {
			if (!found.contains(name)) {
				throw new IllegalStateException("No transit line with name '" + name + "' in the schedule");
			}
		}

		for (TransitLine line : toRemove) {
			removed.lineIds.add(line.getId());
			for (TransitRoute route : line.getRoutes().values()) {
				for (TransitRouteStop stop : route.getStops()) {
					removed.stopFacilities.putIfAbsent(stop.getStopFacility().getId(), stop.getStopFacility());
				}

				double lastOffset = route.getStops().get(route.getStops().size() - 1).getArrivalOffset()
						.or(() -> route.getStops().get(route.getStops().size() - 1).getDepartureOffset())
						.orElse(0.0);

				for (Departure departure : route.getDepartures().values()) {
					removed.vehicleIds.add(departure.getVehicleId());
					removed.departureTimes.add(departure.getDepartureTime());
					removed.firstDeparture = Math.min(removed.firstDeparture, departure.getDepartureTime());
					removed.lastArrival = Math.max(removed.lastArrival, departure.getDepartureTime() + lastOffset);
				}
			}
		}

		for (TransitLine line : toRemove) {
			schedule.removeTransitLine(line);
		}

		// Only drop vehicles that no remaining departure uses.
		Set<Id<org.matsim.vehicles.Vehicle>> stillUsed = schedule.getTransitLines().values().stream()
				.flatMap(l -> l.getRoutes().values().stream()).flatMap(r -> r.getDepartures().values().stream())
				.map(Departure::getVehicleId).collect(Collectors.toSet());

		for (Id<org.matsim.vehicles.Vehicle> vehicleId : removed.vehicleIds) {
			if (!stillUsed.contains(vehicleId) && transitVehicles.getVehicles().containsKey(vehicleId)) {
				transitVehicles.removeVehicle(vehicleId);
			}
		}

		// Stops that are now served by no route must not appear in transfer relations.
		Set<Id<TransitStopFacility>> served = schedule.getTransitLines().values().stream()
				.flatMap(l -> l.getRoutes().values().stream()).flatMap(r -> r.getStops().stream())
				.map(s -> s.getStopFacility().getId()).collect(Collectors.toSet());

		var iterator = schedule.getMinimalTransferTimes().iterator();
		while (iterator.hasNext()) {
			iterator.next();
			Id<TransitStopFacility> from = iterator.getFromStopId();
			Id<TransitStopFacility> to = iterator.getToStopId();
			boolean touchesRemovedStop = removed.stopFacilities.containsKey(from) || removed.stopFacilities.containsKey(to);
			boolean touchesUnservedStop = !served.contains(from) || !served.contains(to);
			if (touchesRemovedStop && touchesUnservedStop) {
				removed.transferTimes.add(new TransferTime(from, to, iterator.getSeconds()));
			}
		}
		// remove after iterating, the iterator must not see the schedule change
		for (TransferTime transfer : removed.transferTimes) {
			schedule.getMinimalTransferTimes().remove(transfer.from(), transfer.to());
		}

		return removed;
	}

	/**
	 * Boundaries of {@code periods} coarse time periods with the same number of departures of the removed lines in
	 * each (quantiles of the departure times), rounded to whole minutes. Gives {@code periods - 1} boundaries.
	 */
	public static List<Double> periodBoundaries(RemovedLines removed, int periods) {
		List<Double> sorted = new ArrayList<>(removed.departureTimes);
		java.util.Collections.sort(sorted);
		List<Double> boundaries = new ArrayList<>();
		for (int k = 1; k < periods; k++) {
			double time = sorted.get(Math.min(sorted.size() - 1, (int) Math.floor((double) k * sorted.size() / periods)));
			boundaries.add(Math.round(time / 60.0) * 60.0);
		}
		return boundaries;
	}

	public static void writeServicePeriods(Path path, RemovedLines removed, int periods) throws IOException {
		List<Double> boundaries = periodBoundaries(removed, periods);
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("period,begin_s,end_s,departures\n");
			for (int period = 0; period < periods; period++) {
				double begin = period == 0 ? removed.firstDeparture : boundaries.get(period - 1);
				double end = period == periods - 1 ? removed.lastArrival : boundaries.get(period);
				long departures = removed.departureTimes.stream()
						.filter(t -> t >= begin - 1e-9 && (t < end || (end == removed.lastArrival && t <= end))).count();
				writer.write(String.format(java.util.Locale.ROOT, "%d,%.0f,%.0f,%d%n", period, begin, end, departures));
			}
		}
	}

	public static void writeRemovedTransferTimes(Path path, RemovedLines removed) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("fromStopId,toStopId,seconds\n");
			for (TransferTime transfer : removed.transferTimes) {
				writer.write(transfer.from() + "," + transfer.to() + "," + transfer.seconds() + "\n");
			}
		}
	}

	/** Town: everything that is not in the corridor. Corridor is matched on the stop name. */
	public static String groupOf(TransitStopFacility facility, List<String> corridorNames) {
		String name = facility.getName() == null ? "" : facility.getName().toLowerCase(Locale.ROOT);
		for (String corridor : corridorNames) {
			if (name.contains(corridor.toLowerCase(Locale.ROOT))) {
				return GROUP_CORRIDOR;
			}
		}
		return GROUP_TOWN;
	}

	public static void writeStopGroups(Path path, RemovedLines removed, List<String> corridorNames) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("stopFacilityId,group\n");
			for (TransitStopFacility facility : removed.stopFacilities.values()) {
				writer.write(facility.getId() + "," + groupOf(facility, corridorNames) + "\n");
			}
		}
	}

	public static void writeRemovedLines(Path path, TransitSchedule original, RemovedLines removed) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("lineId,lineName,routes,departures\n");
			for (Id<TransitLine> id : removed.lineIds) {
				TransitLine line = original.getTransitLines().get(id);
				if (line == null) {
					continue;
				}
				int departures = line.getRoutes().values().stream().mapToInt(r -> r.getDepartures().size()).sum();
				writer.write(id + "," + line.getName() + "," + line.getRoutes().size() + "," + departures + "\n");
			}
		}
	}

	/** Creates {@code count} identical vehicles that start at the depot link. */
	public static void writeFleet(Path path, Network network, Id<Link> depotLink, int count, int capacity,
			double serviceBegin, double serviceEnd, String idPrefix) {
		Link depot = network.getLinks().get(depotLink);
		if (depot == null) {
			throw new IllegalArgumentException("Depot link " + depotLink + " is not in the network");
		}
		if (!depot.getAllowedModes().contains("car")) {
			throw new IllegalArgumentException("Depot link " + depotLink + " does not allow car");
		}

		List<DvrpVehicleSpecification> vehicles = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			vehicles.add(ImmutableDvrpVehicleSpecification.newBuilder() //
					.id(Id.create(idPrefix + i, DvrpVehicle.class)) //
					.startLinkId(depotLink) //
					.serviceBeginTime(serviceBegin) //
					.serviceEndTime(serviceEnd) //
					.capacity(capacity) //
					.build());
		}
		new FleetWriter(vehicles.stream(), new IntegerLoadType("passengers")).write(path.toString());
	}

	public static void main(String[] args) throws ConfigurationException, IOException {
		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("schedule-path", "transit-vehicles-path", "network-path", "output-dir") //
				.allowOptions("lines", "corridor-stops", "depot-stop-name", "fleet-size", "capacity", "output-prefix",
						"service-buffer-minutes") //
				.build();

		Path outputDir = Path.of(cmd.getOptionStrict("output-dir"));
		String prefix = cmd.getOption("output-prefix").orElse("fribourg_drt_");
		Set<String> lineNames = Arrays.stream(cmd.getOption("lines").orElse("533,540").split(",")) //
				.map(String::trim).collect(Collectors.toCollection(LinkedHashSet::new));
		List<String> corridorNames = Arrays.stream(cmd.getOption("corridor-stops")
				.orElse("Villars-le-Grand,Chabrey,Champmartin,Cudrefin").split(",")).map(String::trim).toList();
		String depotStopName = cmd.getOption("depot-stop-name").orElse("Avenches, gare");
		int fleetSize = Integer.parseInt(cmd.getOption("fleet-size").orElse("3"));
		int capacity = Integer.parseInt(cmd.getOption("capacity").orElse("8"));
		double bufferSeconds = 60.0 * Double.parseDouble(cmd.getOption("service-buffer-minutes").orElse("0"));

		Path inputSchedule = Path.of(cmd.getOptionStrict("schedule-path")).toAbsolutePath();
		Path inputVehicles = Path.of(cmd.getOptionStrict("transit-vehicles-path")).toAbsolutePath();
		Path outSchedule = outputDir.resolve(prefix + "transit_schedule.xml.gz").toAbsolutePath();
		Path outVehicles = outputDir.resolve(prefix + "transit_vehicles.xml.gz").toAbsolutePath();
		for (Path out : List.of(outSchedule, outVehicles)) {
			if (out.equals(inputSchedule) || out.equals(inputVehicles)) {
				throw new IllegalArgumentException("Refusing to overwrite baseline input " + out);
			}
		}
		Files.createDirectories(outputDir);

		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new TransitScheduleReader(scenario).readFile(inputSchedule.toString());
		new MatsimVehicleReader(scenario.getTransitVehicles()).readFile(inputVehicles.toString());

		// Keep an untouched copy of the line metadata for the report, because removal drops it.
		Scenario originalScenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new TransitScheduleReader(originalScenario).readFile(inputSchedule.toString());
		TransitSchedule original = originalScenario.getTransitSchedule();

		RemovedLines removed = removeLines(scenario.getTransitSchedule(), scenario.getTransitVehicles(), lineNames);
		LOG.info("Removed lines {} ({} stop facilities kept, {} transit vehicles considered)", removed.lineIds,
				removed.stopFacilities.size(), removed.vehicleIds.size());

		new TransitScheduleWriter(scenario.getTransitSchedule()).writeFile(outSchedule.toString());
		new MatsimVehicleWriter(scenario.getTransitVehicles()).writeFile(outVehicles.toString());
		// Grouping by name of the former stops only. Superseded by stop_groups.csv of GenerateDrtStops,
		// which covers all DRT stops and is assigned by location, so it gets a different file name.
		writeStopGroups(outputDir.resolve("former_stops_by_name.csv"), removed, corridorNames);
		writeRemovedLines(outputDir.resolve("removed_lines.csv"), original, removed);
		writeRemovedTransferTimes(outputDir.resolve("removed_transfer_times.csv"), removed);
		writeServicePeriods(outputDir.resolve("service_periods.csv"), removed, 4);
		LOG.info("Period boundaries (s) for drtPt.periodBoundaries: {}", periodBoundaries(removed, 4));

		// Fleet: depot at the link of the named stop, service hours from the removed lines.
		Network network = NetworkUtils.createNetwork();
		new MatsimNetworkReader(network).readFile(cmd.getOptionStrict("network-path"));

		TransitStopFacility depotStop = removed.stopFacilities.values().stream()
				.filter(f -> depotStopName.equals(f.getName())).filter(f -> f.getLinkId() != null)
				.filter(f -> network.getLinks().containsKey(f.getLinkId()))
				.filter(f -> network.getLinks().get(f.getLinkId()).getAllowedModes().contains("car")).findFirst()
				.orElseThrow(() -> new IllegalStateException(
						"No stop named '" + depotStopName + "' on a car link among the removed lines' stops"));

		double begin = Math.max(0.0, removed.firstDeparture - bufferSeconds);
		double end = removed.lastArrival + bufferSeconds;
		writeFleet(outputDir.resolve(prefix + "fleet.xml.gz"), network, depotStop.getLinkId(), fleetSize,
				capacity, begin, end, "drtpt_");
		LOG.info("Wrote {} DRT vehicles (capacity {}) at link {}, service {} to {}", fleetSize, capacity,
				depotStop.getLinkId(), OptionalTime.defined(begin), OptionalTime.defined(end));
	}
}
