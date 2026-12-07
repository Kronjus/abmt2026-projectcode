package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.switzerland.ch_cmdp.drtpt.SyntheticScheduleBuilder.DrtStop;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import com.google.inject.Inject;
import com.google.inject.Singleton;

import ch.sbb.matsim.routing.pt.raptor.OccupancyData;
import ch.sbb.matsim.routing.pt.raptor.RaptorUtils;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorData;

/**
 * Holds what routing needs of the DRT-in-PT extension: the DRT stops, and the SwissRailRaptor data that was built from the
 * <b>routing copy</b> of the schedule (base schedule plus synthetic lines).
 *
 * <ul>
 * <li>The data is rebuilt only at the start of an iteration ({@link #rebuild(int)}) and handed over atomically, never
 * during the replanning, which is multithreaded (risk R6).</li>
 * <li>The synthetic lines are never put into {@code scenario.getTransitSchedule()}. Only the <em>facilities</em> of the DRT
 * stops are added to it (no lines, no transfer relations), because the fare and the utility look the stops of a DRT
 * leg up there.</li>
 * <li>The first build uses the prior (wait {@code priorWaitMinutes}, ride time free-flow time times
 * {@code detourFactor}). Later builds use the estimates of the {@link PooledDrtEstimator}, fed by
 * {@link DrtFeedbackListener}.</li>
 * </ul>
 */
@Singleton
public class DrtPtRoutingData {
	private static final Logger LOG = LogManager.getLogger(DrtPtRoutingData.class);

	/** The state that routing reads, replaced as a whole. */
	public record Snapshot(SwissRailRaptorData data, SyntheticScheduleBuilder.Result build, int iteration,
			double buildSeconds) {
	}

	private final Scenario scenario;
	private final Config config;
	private final DrtPtConfigGroup drtPt;
	private final OutputDirectoryHierarchy output;
	private final DrtFleetInfo fleet;

	private final Map<Id<TransitStopFacility>, TransitStopFacility> stops = new LinkedHashMap<>();
	private final Map<String, String> groups = new LinkedHashMap<>();
	private final Map<String, String> formerToStop = new LinkedHashMap<>();
	private final List<PrepareDrtPtScenario.TransferTime> removedTransfers = new ArrayList<>();
	private final FreeFlowTimes freeFlow;

	private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();

	@Inject
	public DrtPtRoutingData(Scenario scenario, Config config, OutputDirectoryHierarchy output) {
		this.scenario = scenario;
		this.config = config;
		this.drtPt = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		this.output = output;
		this.fleet = DrtFleetInfo.read(config);

		loadStops();
		loadFormerToStop();
		loadRemovedTransfers();
		this.freeFlow = new FreeFlowTimes(scenario.getNetwork());
	}

	private URL input(String path) {
		return ConfigGroup.getInputFileURL(config.getContext(), path);
	}

	private void loadStops() {
		Scenario stopScenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new TransitScheduleReader(stopScenario).readURL(input(drtPt.stopFacilitiesPath));
		for (TransitStopFacility facility : stopScenario.getTransitSchedule().getFacilities().values()) {
			stops.put(facility.getId(), facility);
			groups.put(facility.getId().toString(),
					String.valueOf(facility.getAttributes().getAttribute("drtpt.group")));
			// Only the facilities go into the schedule of the mobsim, never a line. The fare and the utility look the
			// stop of a DRT leg up here.
			if (!scenario.getTransitSchedule().getFacilities().containsKey(facility.getId())) {
				scenario.getTransitSchedule().addStopFacility(facility);
			}
		}
		if (stops.isEmpty()) {
			throw new IllegalStateException("No DRT stops in " + drtPt.stopFacilitiesPath);
		}
		LOG.info("DRT-in-PT: {} DRT stops from {}", stops.size(), drtPt.stopFacilitiesPath);
	}

	private void loadFormerToStop() {
		for (String[] row : readCsv(drtPt.formerToStopPath)) {
			if (row.length >= 2 && !row[1].isBlank()) {
				formerToStop.put(row[0], row[1]);
			}
		}
	}

	private void loadRemovedTransfers() {
		for (String[] row : readCsv(drtPt.removedTransferTimesPath)) {
			removedTransfers.add(new PrepareDrtPtScenario.TransferTime(Id.create(row[0], TransitStopFacility.class),
					Id.create(row[1], TransitStopFacility.class), Double.parseDouble(row[2])));
		}
	}

	private List<String[]> readCsv(String path) {
		try (var stream = input(path).openStream()) {
			List<String> lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
			List<String[]> rows = new ArrayList<>();
			for (String line : lines.subList(1, lines.size())) { // header
				if (!line.isBlank()) {
					rows.add(line.split(","));
				}
			}
			return rows;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	public Map<Id<TransitStopFacility>, TransitStopFacility> stops() {
		return stops;
	}

	/** Group (town or corridor) of the DRT stop on a link: there is at most one stop per link. */
	public Map<org.matsim.api.core.v01.Id<org.matsim.api.core.v01.network.Link>, String> groupsByLink() {
		Map<org.matsim.api.core.v01.Id<org.matsim.api.core.v01.network.Link>, String> map = new LinkedHashMap<>();
		for (TransitStopFacility stop : stops.values()) {
			map.put(stop.getLinkId(), groups.get(stop.getId().toString()));
		}
		return map;
	}

	public FreeFlowTimes freeFlow() {
		return freeFlow;
	}

	public DrtFleetInfo fleet() {
		return fleet;
	}

	/** The current routing data. Built with the prior on first use, for the routing before the first iteration. */
	public Snapshot snapshot() {
		Snapshot current = snapshot.get();
		if (current == null) {
			synchronized (this) {
				current = snapshot.get();
				if (current == null) {
					current = rebuild(0);
				}
			}
		}
		return current;
	}

	/** Free-flow car time between two DRT stops, the reference of the ride time T. */
	public double freeFlow_s(TransitStopFacility from, TransitStopFacility to) {
		return freeFlow.between(from.getLinkId(), to.getLinkId()).time_s();
	}

	/** Id of the DRT stop on a link: there is at most one stop per link. */
	public Map<Id<Link>, String> stopIdsByLink() {
		Map<Id<Link>, String> map = new LinkedHashMap<>();
		for (TransitStopFacility stop : stops.values()) {
			map.put(stop.getLinkId(), stop.getId().toString());
		}
		return map;
	}

	/** Origin group (town or corridor) of a DRT stop. */
	public String group(TransitStopFacility stop) {
		return groups.getOrDefault(stop.getId().toString(), DrtStopGroups.TOWN);
	}

	/** The ordered stop pairs that get a synthetic line (straight-line distance above {@code minPairDistance}). */
	public List<TransitStopFacility[]> pairs() {
		List<TransitStopFacility[]> pairs = new ArrayList<>();
		for (TransitStopFacility from : stops.values()) {
			for (TransitStopFacility to : stops.values()) {
				if (from != to
						&& CoordUtils.calcEuclideanDistance(from.getCoord(), to.getCoord()) > drtPt.minPairDistance) {
					pairs.add(new TransitStopFacility[] { from, to });
				}
			}
		}
		return pairs;
	}

	/** Builds the routing copy from the prior (iteration 0, or no observations yet). */
	public synchronized Snapshot rebuild(int iteration) {
		return rebuild(iteration, SyntheticScheduleBuilder.prior(drtPt, this::freeFlow_s));
	}

	/**
	 * Builds the routing copy with the given expected waits and ride times and the RAPTOR data, and hands them over
	 * atomically. Call only at the start of an iteration, never during the replanning.
	 */
	public synchronized Snapshot rebuild(int iteration, SyntheticScheduleBuilder.Times times) {
		long start = System.nanoTime();

		List<DrtStop> drtStops = SyntheticScheduleBuilder.stops(stops.values(), groups);

		SyntheticScheduleBuilder.Result build = SyntheticScheduleBuilder.build(scenario.getTransitSchedule(),
				scenario.getTransitVehicles(), drtStops, times, formerToStop, removedTransfers, drtPt,
				fleet.serviceBegin(), fleet.serviceEnd());

		SwissRailRaptorData data = SwissRailRaptorData.create(build.routingSchedule, build.vehicles,
				RaptorUtils.createStaticConfig(config), scenario.getNetwork(), new OccupancyData());

		double seconds = (System.nanoTime() - start) / 1e9;
		Snapshot result = new Snapshot(data, build, iteration, seconds);
		snapshot.set(result);

		Runtime runtime = Runtime.getRuntime();
		long heapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1 << 20);
		LOG.info("DRT-in-PT routing copy, iteration {}: {} synthetic lines, {} departures, {} transfer relations re-added, "
				+ "RAPTOR data built in {} s, heap in use {} MB", iteration, build.lines, build.departures,
				build.transfersReadded, String.format(Locale.ROOT, "%.1f", seconds), heapMb);
		log(iteration, build, seconds, heapMb);
		return result;
	}

	private void log(int iteration, SyntheticScheduleBuilder.Result build, double seconds, long heapMb) {
		Path file = Path.of(output.getOutputFilename("drt_routing_rebuild.csv"));
		try {
			boolean header = !Files.exists(file);
			try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND)) {
				if (header) {
					writer.write("iteration,syntheticLines,departures,transfersReadded,buildSeconds,heapInUseMb\n");
				}
				writer.write(String.format(Locale.ROOT, "%d,%d,%d,%d,%.2f,%d%n", iteration, build.lines, build.departures,
						build.transfersReadded, seconds, heapMb));
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
