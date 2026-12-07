package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Anchor;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Destination;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Home;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Result;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Stop;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.geopkg.FeatureEntry;
import org.geotools.geopkg.GeoPackage;
import org.locationtech.jts.geom.Coordinate;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.population.io.StreamingPopulationReader;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.CommandLine.ConfigurationException;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.core.utils.geometry.geotools.MGC;
import org.matsim.core.utils.gis.PointFeatureFactory;
import org.matsim.core.utils.gis.PolylineFeatureFactory;
import org.matsim.facilities.ActivityFacility;
import org.matsim.facilities.MatsimFacilitiesReader;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitScheduleWriter;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * Step 1 of the DRT-in-PT spec: generates the DRT stops like the Uvrier SmartShuttle pilot
 * (see {@link DrtStopGenerator}). All parameters come from {@link DrtPtConfigGroup}, either from
 * {@code --config-path} or as {@code --config:drtPt.<name> <value>}.
 *
 * <p>Writes new files into {@code --output-dir}, never touches the scenario inputs:
 * {@code drt_stop_facilities.xml.gz}, {@code drt_stops.csv}, {@code stop_groups.csv},
 * {@code former_to_stop.csv}, {@code drt_stops.gpkg} (layers stops, eligible_links, homes,
 * homes_uncovered, former_stops) and {@code summary.txt}.
 *
 * <p>Exit code 2: more stops than {@code maxStops}, the files are written for inspection but the
 * run must be approved. Exit code 3: town coverage below {@code minTownCoverage}.
 */
public class GenerateDrtStops {
	private static final Logger LOG = LogManager.getLogger(GenerateDrtStops.class);

	public static void main(String[] args) throws ConfigurationException, IOException {
		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("schedule-path", "network-path", "facilities-path", "output-dir") //
				.allowOptions("config-path", "lines", "depot-stop-name", "crs", "service-begin", "service-end",
						"population-path") //
				.build();

		Config config = cmd.hasOption("config-path")
				? ConfigUtils.loadConfig(cmd.getOptionStrict("config-path"), new DrtPtConfigGroup())
				: ConfigUtils.createConfig(new DrtPtConfigGroup());
		cmd.applyConfiguration(config);
		DrtPtConfigGroup drtPt = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		drtPt.checkConsistency(config);

		Set<String> lineNames = Arrays.stream(cmd.getOption("lines").orElse("533,540").split(",")).map(String::trim)
				.collect(Collectors.toCollection(LinkedHashSet::new));

		int exit = run(drtPt, Path.of(cmd.getOptionStrict("schedule-path")), Path.of(cmd.getOptionStrict("network-path")),
				Path.of(cmd.getOptionStrict("facilities-path")), Path.of(cmd.getOptionStrict("output-dir")), lineNames,
				cmd.getOption("depot-stop-name").orElse("Avenches, gare"), cmd.getOption("crs").orElse("EPSG:2056"),
				Double.parseDouble(cmd.getOption("service-begin").orElse("21600")),
				Double.parseDouble(cmd.getOption("service-end").orElse("75240")),
				cmd.getOption("population-path").map(Path::of).orElse(null));
		if (exit != 0) {
			System.exit(exit);
		}
	}

	/** First token of a stop id before ':' or '.', the UIC number the fare zones are keyed by. */
	static String uicOf(String stopId) {
		return stopId.split("[:\\.]")[0];
	}

	public static int run(DrtPtConfigGroup config, Path schedulePath, Path networkPath, Path facilitiesPath,
			Path outputDir, Set<String> lineNames, String depotStopName, String crsName, double serviceBegin,
			double serviceEnd) throws IOException {
		return run(config, schedulePath, networkPath, facilitiesPath, outputDir, lineNames, depotStopName, crsName,
				serviceBegin, serviceEnd, null);
	}

	/** Activity types whose locations count as destinations. */
	static final Set<String> DESTINATION_TYPES = Set.of("education", "shop", "leisure", "work", "other");

	/**
	 * The locations that the sample visits for a non-home activity inside the catchment, with the number of visits
	 * (plan activities of the 10% sample). A location is a facility, or a coordinate if there is no facility.
	 */
	static List<Destination> readDestinations(Path populationPath, DrtStopGenerator generator) {
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		Map<String, int[]> visits = new LinkedHashMap<>();
		Map<String, Coord> where = new LinkedHashMap<>();
		Map<String, String> types = new LinkedHashMap<>();

		StreamingPopulationReader reader = new StreamingPopulationReader(scenario);
		reader.addAlgorithm(person -> {
			Plan plan = person.getSelectedPlan();
			if (plan == null) {
				return;
			}
			for (PlanElement element : plan.getPlanElements()) {
				if (element instanceof Activity activity && DESTINATION_TYPES.contains(activity.getType())
						&& activity.getCoord() != null && generator.inCatchment(activity.getCoord())) {
					String location = activity.getFacilityId() != null ? activity.getFacilityId().toString()
							: String.format(Locale.ROOT, "%.0f,%.0f", activity.getCoord().getX(), activity.getCoord().getY());
					String key = activity.getType() + ":" + location;
					visits.computeIfAbsent(key, k -> new int[1])[0]++;
					where.putIfAbsent(key, activity.getCoord());
					types.putIfAbsent(key, activity.getType());
				}
			}
		});
		reader.readFile(populationPath.toString());

		List<Destination> list = new ArrayList<>();
		for (String key : visits.keySet().stream().sorted().toList()) {
			list.add(new Destination(key, types.get(key), where.get(key), visits.get(key)[0]));
		}
		return list;
	}

	/**
	 * 0 if all is well, 2 if there are more stops than {@code maxStops} (stop and report, a decision is needed), 3 if the
	 * town coverage is below {@code minTownCoverage}.
	 */
	static int verdict(DrtPtConfigGroup config, DrtStopGenerator generator, Result result) {
		if (result.stops.size() > config.maxStops) {
			System.out.println("STOP: " + result.stops.size() + " stops exceed maxStops=" + config.maxStops
					+ ". Files were written for inspection. A decision is needed before continuing.");
			return 2;
		}
		try {
			generator.checkTownCoverage(result);
		} catch (IllegalStateException e) {
			System.out.println("FAILED: " + e.getMessage());
			return 3;
		}
		return 0;
	}

	public static int run(DrtPtConfigGroup config, Path schedulePath, Path networkPath, Path facilitiesPath,
			Path outputDir, Set<String> lineNames, String depotStopName, String crsName, double serviceBegin,
			double serviceEnd, Path populationPath) throws IOException {
		Files.createDirectories(outputDir);

		// --- inputs
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new TransitScheduleReader(scenario).readFile(schedulePath.toString());
		TransitSchedule schedule = scenario.getTransitSchedule();

		Network network = NetworkUtils.createNetwork();
		new MatsimNetworkReader(network).readFile(networkPath.toString());

		Scenario facilityScenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new MatsimFacilitiesReader(facilityScenario).readFile(facilitiesPath.toString());

		DrtStopGenerator generator = new DrtStopGenerator(config);

		// --- former stops of the removed lines, merged by name into one anchor per stop name
		Map<Id<TransitStopFacility>, TransitStopFacility> former = new LinkedHashMap<>();
		for (TransitLine line : schedule.getTransitLines().values()) {
			if (!lineNames.contains(line.getName())) {
				continue;
			}
			for (TransitRoute route : line.getRoutes().values()) {
				for (TransitRouteStop stop : route.getStops()) {
					former.putIfAbsent(stop.getStopFacility().getId(), stop.getStopFacility());
				}
			}
		}
		if (former.isEmpty()) {
			throw new IllegalStateException("No stops found for lines " + lineNames);
		}

		Map<String, List<TransitStopFacility>> byName = new LinkedHashMap<>();
		former.values().stream().sorted(Comparator.comparing(f -> f.getId().toString()))
				.forEach(f -> byName.computeIfAbsent(f.getName(), k -> new ArrayList<>()).add(f));

		List<Anchor> anchors = new ArrayList<>();
		for (Map.Entry<String, List<TransitStopFacility>> entry : byName.entrySet()) {
			List<TransitStopFacility> group = entry.getValue();
			double cx = group.stream().mapToDouble(f -> f.getCoord().getX()).average().orElseThrow();
			double cy = group.stream().mapToDouble(f -> f.getCoord().getY()).average().orElseThrow();
			Coord centroid = new Coord(cx, cy);
			// representative: the member closest to the centroid whose link exists in the network
			TransitStopFacility representative = group.stream()
					.filter(f -> f.getLinkId() != null && network.getLinks().containsKey(f.getLinkId()))
					.min(Comparator.comparingDouble(f -> CoordUtils.calcEuclideanDistance(f.getCoord(), centroid)))
					.orElse(group.get(0));
			anchors.add(new Anchor(entry.getKey(), uicOf(representative.getId().toString()), representative.getCoord(),
					representative.getLinkId(), group.stream().map(f -> f.getId().toString()).toList(),
					DrtStopGenerator.KIND_FORMER));
		}
		anchors.sort(Comparator.comparing(Anchor::name));

		// --- depot: the link of the named stop
		Id<Link> depotLink = former.values().stream().filter(f -> depotStopName.equals(f.getName()))
				.map(TransitStopFacility::getLinkId).filter(id -> id != null && network.getLinks().containsKey(id))
				.filter(id -> network.getLinks().get(id).getAllowedModes().contains("car")).findFirst()
				.orElseThrow(() -> new IllegalStateException("No car link for depot stop '" + depotStopName + "'"));

		// --- homes and school sites from the facilities
		List<Home> homes = new ArrayList<>();
		List<ActivityFacility> education = new ArrayList<>();
		List<Coord> centreCoords = new ArrayList<>(DrtPtConfigGroup.parseCoords(config.townCentres));
		centreCoords.addAll(DrtPtConfigGroup.parseCoords(config.corridorCentres));
		double homeWindow = Math.max(config.townRadius, config.villageCoreRadius) + 2 * config.coverageRadius;

		List<ActivityFacility> facilities = new ArrayList<>(facilityScenario.getActivityFacilities().getFacilities().values());
		facilities.sort(Comparator.comparing(f -> f.getId().toString()));
		for (ActivityFacility facility : facilities) {
			if (centreCoords.stream().noneMatch(c -> CoordUtils.calcEuclideanDistance(c, facility.getCoord()) <= homeWindow)) {
				continue;
			}
			if (facility.getActivityOptions().containsKey("home")) {
				homes.add(new Home(facility.getId().toString(), facility.getCoord(), facility.getLinkId()));
			}
			if (facility.getActivityOptions().containsKey("education") && generator.inCatchment(facility.getCoord())) {
				education.add(facility);
			}
		}

		List<Anchor> schools = new ArrayList<>();
		int smallSites = 0;
		boolean[] clustered = new boolean[education.size()];
		for (int i = 0; i < education.size(); i++) {
			if (clustered[i]) {
				continue;
			}
			double sx = 0.0;
			double sy = 0.0;
			int count = 0;
			for (int j = i; j < education.size(); j++) {
				if (!clustered[j] && CoordUtils.calcEuclideanDistance(education.get(i).getCoord(),
						education.get(j).getCoord()) <= config.educationClusterRadius) {
					clustered[j] = true;
					sx += education.get(j).getCoord().getX();
					sy += education.get(j).getCoord().getY();
					count++;
				}
			}
			if (count < config.educationMinFacilities) {
				smallSites++;
				continue;
			}
			schools.add(new Anchor("School site " + (schools.size() + 1) + " (" + count + " education facilities)", "0",
					new Coord(sx / count, sy / count), education.get(i).getLinkId(), List.of(),
					DrtStopGenerator.KIND_EDUCATION));
		}

		LOG.info("Generating stops from {} former-stop anchors ({} facilities), {} school sites, {} homes", anchors.size(),
				former.size(), schools.size(), homes.size());
		List<Destination> destinations = populationPath == null ? List.of()
				: readDestinations(populationPath, generator);
		LOG.info("{} destination locations of the sample inside the catchment", destinations.size());
		Result result = generator.generate(network, depotLink, anchors, schools, homes, destinations);

		if (smallSites > 0) {
			result.notes.add(smallSites + " education site(s) with fewer than " + config.educationMinFacilities
					+ " facilities are not treated as key destinations (educationMinFacilities); they get a stop "
					+ "only through the infill, where homes are near");
		}

		// the former facilities that were merged into an anchor must all be mapped
		for (TransitStopFacility facility : former.values()) {
			result.formerToStop.putIfAbsent(facility.getId().toString(), null);
		}

		// --- outputs
		writeFacilities(outputDir.resolve("drt_stop_facilities.xml.gz"), result);
		writeStopsCsv(outputDir.resolve("drt_stops.csv"), result);
		writeStopGroups(outputDir.resolve("stop_groups.csv"), result);
		writeFormerToStop(outputDir.resolve("former_to_stop.csv"), result);
		writeMap(outputDir.resolve("drt_stops.gpkg"), MGC.getCRS(crsName), result, homes, former.values(),
				config.coverageRadius);

		String summary = summary(config, result, anchors, schools, education.size(), former.size(), homes.size(),
				serviceBegin, serviceEnd);
		Files.writeString(outputDir.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
		System.out.println(summary);

		return verdict(config, generator, result);
	}

	// ---- writers ----

	public static void writeFacilities(Path path, Result result) {
		TransitScheduleFactory factory = new TransitScheduleFactoryImpl();
		TransitSchedule schedule = factory.createTransitSchedule();
		for (Stop stop : result.stops) {
			TransitStopFacility facility = factory.createTransitStopFacility(
					Id.create(stop.id(), TransitStopFacility.class), stop.coord(), false);
			facility.setName(stop.name());
			facility.setLinkId(stop.link());
			facility.getAttributes().putAttribute("drtpt.kind", stop.kind());
			facility.getAttributes().putAttribute("drtpt.group", stop.group());
			facility.getAttributes().putAttribute("drtpt.needsMarking", stop.needsMarking());
			facility.getAttributes().putAttribute("drtpt.formerStopIds", String.join("|", stop.formerIds()));
			schedule.addStopFacility(facility);
		}
		new TransitScheduleWriter(schedule).writeFile(path.toString());
	}

	public static void writeStopsCsv(Path path, Result result) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("stopFacilityId,name,kind,group,linkId,x,y,needs_marking,formerStopIds\n");
			for (Stop stop : result.stops) {
				writer.write(String.format(Locale.ROOT, "%s,\"%s\",%s,%s,%s,%.1f,%.1f,%s,%s%n", stop.id(), stop.name(),
						stop.kind(), stop.group(), stop.link(), stop.coord().getX(), stop.coord().getY(),
						stop.needsMarking(), String.join("|", stop.formerIds())));
			}
		}
	}

	/** Every stop exactly once: {@code stopFacilityId,group}. */
	public static void writeStopGroups(Path path, Result result) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("stopFacilityId,group\n");
			for (Stop stop : result.stops) {
				writer.write(stop.id() + "," + stop.group() + "\n");
			}
		}
	}

	/** Which DRT stop replaces each former facility, to carry the transfer relations over. */
	public static void writeFormerToStop(Path path, Result result) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("formerStopFacilityId,stopFacilityId\n");
			for (Map.Entry<String, String> entry : result.formerToStop.entrySet()) {
				writer.write(entry.getKey() + "," + (entry.getValue() == null ? "" : entry.getValue()) + "\n");
			}
		}
	}

	public static void writeMap(Path path, CoordinateReferenceSystem crs, Result result, List<Home> homes,
			Collection<TransitStopFacility> formerFacilities, double coverageRadius) throws IOException {
		File file = path.toFile();
		if (file.exists() && !file.delete()) {
			throw new IOException("Cannot replace " + file);
		}
		GeoPackage geoPackage = new GeoPackage(file);
		geoPackage.init();
		try {
			// stops
			PointFeatureFactory stopFactory = new PointFeatureFactory.Builder().setCrs(crs).setName("stops")
					.addAttribute("id", String.class).addAttribute("name", String.class)
					.addAttribute("kind", String.class).addAttribute("grp", String.class)
					.addAttribute("link", String.class).addAttribute("former", String.class)
					.addAttribute("needs_marking", Boolean.class).create();
			DefaultFeatureCollection stops = new DefaultFeatureCollection();
			for (Stop stop : result.stops) {
				stops.add(stopFactory.createPoint(new Coordinate(stop.coord().getX(), stop.coord().getY()),
						new Object[] { stop.id(), stop.name(), stop.kind(), stop.group(), stop.link().toString(),
								String.join("|", stop.formerIds()), stop.needsMarking() },
						null));
			}
			add(geoPackage, "stops", stops);

			// eligible links
			PolylineFeatureFactory linkFactory = new PolylineFeatureFactory.Builder().setCrs(crs).setName("eligible_links")
					.addAttribute("id", String.class).addAttribute("speed_kmh", Double.class)
					.addAttribute("length_m", Double.class).create();
			DefaultFeatureCollection links = new DefaultFeatureCollection();
			for (Link link : result.eligibleLinks) {
				Coord a = link.getFromNode().getCoord();
				Coord b = link.getToNode().getCoord();
				links.add(linkFactory.createPolyline(
						new Coordinate[] { new Coordinate(a.getX(), a.getY()), new Coordinate(b.getX(), b.getY()) },
						new Object[] { link.getId().toString(), link.getFreespeed() * 3.6, link.getLength() }, null));
			}
			add(geoPackage, "eligible_links", links);

			// homes, and the uncovered ones as their own layer
			PointFeatureFactory homeFactory = new PointFeatureFactory.Builder().setCrs(crs).setName("homes")
					.addAttribute("id", String.class).addAttribute("grp", String.class)
					.addAttribute("beeline_m", Double.class).addAttribute("walking_m", Double.class)
					.addAttribute("covered", Integer.class).create();
			// the table is named after the feature type, so the uncovered layer needs a type of its own
			PointFeatureFactory uncoveredFactory = new PointFeatureFactory.Builder().setCrs(crs)
					.setName("homes_uncovered").addAttribute("id", String.class).addAttribute("grp", String.class)
					.addAttribute("beeline_m", Double.class).addAttribute("walking_m", Double.class)
					.addAttribute("covered", Integer.class).create();
			DefaultFeatureCollection allHomes = new DefaultFeatureCollection();
			DefaultFeatureCollection uncovered = new DefaultFeatureCollection();
			for (int i = 0; i < homes.size(); i++) {
				int covered = result.homeBeeline[i] <= coverageRadius ? 1 : 0;
				SimpleFeature feature = homeFactory.createPoint(
						new Coordinate(homes.get(i).coord().getX(), homes.get(i).coord().getY()),
						new Object[] { homes.get(i).id(), result.homeGroup[i], result.homeBeeline[i],
								result.homeWalking[i], covered },
						null);
				allHomes.add(feature);
				if (covered == 0 && !DrtStopGroups.OUTSIDE.equals(result.homeGroup[i])) {
					uncovered.add(uncoveredFactory.createPoint(
							new Coordinate(homes.get(i).coord().getX(), homes.get(i).coord().getY()),
							new Object[] { homes.get(i).id(), result.homeGroup[i], result.homeBeeline[i],
									result.homeWalking[i], 0 },
							null));
				}
			}
			add(geoPackage, "homes", allHomes);
			add(geoPackage, "homes_uncovered", uncovered);

			// all former facilities, to see which ones were merged
			PointFeatureFactory formerFactory = new PointFeatureFactory.Builder().setCrs(crs).setName("former_stops")
					.addAttribute("id", String.class).addAttribute("name", String.class)
					.addAttribute("replaced_by", String.class).create();
			DefaultFeatureCollection formerStops = new DefaultFeatureCollection();
			for (TransitStopFacility facility : formerFacilities) {
				formerStops.add(formerFactory.createPoint(
						new Coordinate(facility.getCoord().getX(), facility.getCoord().getY()),
						new Object[] { facility.getId().toString(), facility.getName(),
								String.valueOf(result.formerToStop.get(facility.getId().toString())) },
						null));
			}
			add(geoPackage, "former_stops", formerStops);

			// the destinations and whether a stop reaches them
			PointFeatureFactory destinationFactory = new PointFeatureFactory.Builder().setCrs(crs).setName("destinations")
					.addAttribute("id", String.class).addAttribute("type", String.class)
					.addAttribute("visits", Integer.class).addAttribute("nearest_m", Double.class)
					.addAttribute("covered", Integer.class).create();
			DefaultFeatureCollection destinations = new DefaultFeatureCollection();
			for (int i = 0; i < result.destinations.size(); i++) {
				var d = result.destinations.get(i);
				destinations.add(destinationFactory.createPoint(new Coordinate(d.coord().getX(), d.coord().getY()),
						new Object[] { d.id(), d.type(), d.visits(), result.destinationDistance[i],
								result.destinationDistance[i] <= coverageRadius ? 1 : 0 },
						null));
			}
			add(geoPackage, "destinations", destinations);
		} finally {
			geoPackage.close();
		}
	}

	private static void add(GeoPackage geoPackage, String table, DefaultFeatureCollection features) throws IOException {
		if (features.isEmpty()) {
			return; // GeoPackage cannot create a layer without features
		}
		FeatureEntry entry = new FeatureEntry();
		entry.setTableName(table);
		geoPackage.add(entry, features);
	}

	// ---- summary ----

	static String summary(DrtPtConfigGroup config, Result result, List<Anchor> anchors, List<Anchor> schools,
			int educationFacilities, int formerFacilities, int homes, double serviceBegin, double serviceEnd) {
		StringBuilder s = new StringBuilder();
		s.append("DRT STOP GENERATION\n===================\n");
		s.append(String.format("Stops: %d (limit maxStops=%d)%s%n", result.stops.size(), config.maxStops,
				result.stops.size() > config.maxStops ? "   *** EXCEEDS THE LIMIT ***" : ""));

		Map<String, Long> byGroup = result.stops.stream().collect(Collectors.groupingBy(Stop::group, LinkedHashMap::new,
				Collectors.counting()));
		Map<String, Long> byKind = result.stops.stream().collect(Collectors.groupingBy(Stop::kind, LinkedHashMap::new,
				Collectors.counting()));
		s.append("  by group: ").append(byGroup).append("\n  by kind:  ").append(byKind).append("\n");
		long marking = result.stops.stream().filter(Stop::needsMarking).count();
		s.append(String.format("  stops that need marking (on links faster than %.0f km/h, repair pass in town for "
				+ "clusters of at least %d uncovered homes): %d%n", config.maxStopSpeedKmh, config.repairMinClusterHomes,
				marking));
		s.append(String.format("  anchors from former stops: %d placed of %d names (%d former facilities merged by name)%n",
				result.anchorsPlaced, result.anchorsRequested, formerFacilities));
		s.append(String.format("  school sites: %d education facilities in the catchment, %d sites, %d with a stop of their own%n",
				educationFacilities, schools.size(), result.educationPlaced));
		s.append("  shopping: not identifiable (the scenario has no shop names or sizes, 'shop' is an option of almost "
				+ "every facility), no shopping anchors were added\n");
		for (String note : result.notes) {
			s.append("  note: ").append(note).append("\n");
		}

		s.append("\nEligible links (car, in the depot's connected component, <= ").append(config.maxStopSpeedKmh)
				.append(" km/h, inside a radius): ").append(result.eligibleLinks.size()).append(", with a home within ")
				.append(config.coverageRadius).append(" m: ").append(result.candidateLinks).append("\n");
		s.append("Eligible links skipped because they are not connected to the depot: ")
				.append(result.eligibleLinksNotConnected).append("\n");

		s.append("\nSpacing (metres to the nearest other stop)\n");
		s.append(spacing("  all stops   ", result.allNearestNeighbour));
		s.append(spacing("  infill stops", result.infillNearestNeighbour));

		s.append(String.format("%nCoverage of %d homes (the 10%% sample: facilities with a home option; coverage radius %.0f m)%n",
				homes, config.coverageRadius));
		for (Map.Entry<String, DrtStopGenerator.Coverage> entry : result.coverage.entrySet()) {
			DrtStopGenerator.Coverage c = entry.getValue();
			s.append(String.format(Locale.ROOT,
					"  %-9s homes=%4d  within radius (beeline)=%.1f%%  walking<=%.0f m (est.)=%.1f%%  "
							+ "beeline mean=%.0f max=%.0f m  walking mean=%.0f max=%.0f m%n",
					entry.getKey(), c.homes, 100.0 * c.share(), config.coverageRadius * 1.3, 100.0 * c.walkingShare(),
					c.meanBeeline, c.maxBeeline, c.meanWalking, c.maxWalking));
		}
		if (result.uncoveredAreas.isEmpty()) {
			s.append("  uncovered areas: none\n");
		} else {
			s.append("  uncovered areas (groups of homes within 300 m, centre in the scenario's coordinates):\n");
			for (DrtStopGenerator.UncoveredArea area : result.uncoveredAreas) {
				s.append(String.format(Locale.ROOT, "    (%.0f, %.0f)  homes=%d  nearest stop %.0f m%n", area.centre().getX(),
						area.centre().getY(), area.homes(), area.nearestStop()));
			}
		}

		if (!result.destinations.isEmpty()) {
			s.append(String.format("%nDestination coverage (non-home activity locations of the sample, %d locations; clusters of at "
					+ "least %d locations or %d visits get a stop, %d destination stops added, %d clusters could not be served)%n",
					result.destinations.size(), config.destinationMinLocations, config.destinationMinVisits,
					result.destinationStops, result.destinationClustersUnplaced));
			if (!result.unservedClusters.isEmpty()) {
				s.append(String.format("  clusters that could not be served (an extra stop would need an eligible link):%n"));
				for (DrtStopGenerator.UnservedCluster c : result.unservedClusters) {
					s.append(String.format(Locale.ROOT, "    (%.0f, %.0f)  locations=%d  visits=%d  types=%s  %s%n",
							c.centre().getX(), c.centre().getY(), c.locations(), c.visits(), c.types(), c.reason()));
				}
			}
			s.append(String.format("  %-10s %-9s %9s %9s %11s %9s %11s%n", "type", "zone", "locations", "covered",
					"share loc.", "visits", "share vis."));
			for (DrtStopGenerator.DestinationCoverage c : result.destinationCoverage) {
				s.append(String.format(Locale.ROOT, "  %-10s %-9s %9d %9d %10.1f%% %9d %10.1f%%%n", c.type(), c.group(),
						c.locations(), c.coveredLocations(), 100.0 * c.coveredLocations() / c.locations(), c.visits(),
						100.0 * c.coveredVisits() / Math.max(1, c.visits())));
			}
		}

		// pipeline consequence: number of synthetic lines and departures
		int n = result.stops.size();
		long pairs = 0;
		for (Stop a : result.stops) {
			for (Stop b : result.stops) {
				if (a != b && CoordUtils.calcEuclideanDistance(a.coord(), b.coord()) > config.minPairDistance) {
					pairs++;
				}
			}
		}
		double headwayMinutes = 2.0 * config.priorWaitMinutes;
		long departuresPerPair = (long) Math.ceil((serviceEnd - serviceBegin) / 60.0 / headwayMinutes);
		s.append(String.format(Locale.ROOT,
				"%nPipeline consequence (synthetic lines, prior wait %.1f min, headway %.1f min, service %.1f h)%n",
				config.priorWaitMinutes, headwayMinutes, (serviceEnd - serviceBegin) / 3600.0));
		s.append(String.format("  ordered pairs n(n-1) = %d, above minPairDistance (%.0f m) = %d synthetic lines/routes%n",
				(long) n * (n - 1), config.minPairDistance, pairs));
		s.append(String.format("  departures per pair and day = %d, departures per day in total = %d%n", departuresPerPair,
				pairs * departuresPerPair));
		return s.toString();
	}

	private static String spacing(String label, double[] sorted) {
		if (sorted.length == 0) {
			return label + ": no data\n";
		}
		return String.format(Locale.ROOT, "%s: n=%d  min=%.0f  p10=%.0f  median=%.0f  p90=%.0f  max=%.0f%n", label,
				sorted.length, sorted[0], DrtStopGenerator.percentile(sorted, 0.10),
				DrtStopGenerator.percentile(sorted, 0.50), DrtStopGenerator.percentile(sorted, 0.90),
				sorted[sorted.length - 1]);
	}
}
