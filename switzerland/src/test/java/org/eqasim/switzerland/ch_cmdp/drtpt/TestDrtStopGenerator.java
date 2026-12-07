package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Anchor;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Destination;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Home;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Result;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Stop;
import org.geotools.geopkg.GeoPackage;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.NetworkCleaner;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.core.utils.geometry.geotools.MGC;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;

/**
 * Step 1 acceptance tests for the DRT stop generator, on a small grid: a 15 x 15 node road grid with
 * 100 m links (30 km/h) around a town centre, a fast road at its edge, a village near one corner,
 * and a disconnected island that must not receive stops.
 */
public class TestDrtStopGenerator {
	private static final double X0 = 2570000.0;
	private static final double Y0 = 1190000.0;
	private static final int N = 15;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private DrtPtConfigGroup config;
	private Network network;
	private Id<Link> depot;
	private List<Anchor> anchors;
	private List<Anchor> schools;
	private List<Home> homes;
	private Result result;
	private DrtStopGenerator generator;

	private static Network buildNetwork() {
		Network network = NetworkUtils.createNetwork();
		Node[][] nodes = new Node[N][N];
		for (int i = 0; i < N; i++) {
			for (int j = 0; j < N; j++) {
				nodes[i][j] = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + i + "_" + j),
						new Coord(X0 + 100.0 * i, Y0 + 100.0 * j));
			}
		}
		for (int i = 0; i < N; i++) {
			for (int j = 0; j < N; j++) {
				if (i + 1 < N) {
					both(network, nodes[i][j], nodes[i + 1][j], "h" + i + "_" + j, j == N - 1 ? 50.0 : 30.0);
				}
				if (j + 1 < N) {
					both(network, nodes[i][j], nodes[i][j + 1], "v" + i + "_" + j, 30.0);
				}
			}
		}
		// spur A (north-west of the town) and spur C (south), served by 50 km/h roads only
		Node spurA0 = NetworkUtils.createAndAddNode(network, Id.createNodeId("sa0"), new Coord(X0 + 300.0, Y0 + 1500.0));
		Node spurA1 = NetworkUtils.createAndAddNode(network, Id.createNodeId("sa1"), new Coord(X0 + 300.0, Y0 + 1600.0));
		Node spurA2 = NetworkUtils.createAndAddNode(network, Id.createNodeId("sa2"), new Coord(X0 + 300.0, Y0 + 1700.0));
		both(network, nodes[3][14], spurA0, "spurA_0", 50.0);
		both(network, spurA0, spurA1, "spurA_1", 50.0);
		both(network, spurA1, spurA2, "spurA_2", 50.0);
		Node spurC0 = NetworkUtils.createAndAddNode(network, Id.createNodeId("sc0"), new Coord(X0 + 300.0, Y0 - 100.0));
		Node spurC1 = NetworkUtils.createAndAddNode(network, Id.createNodeId("sc1"), new Coord(X0 + 300.0, Y0 - 200.0));
		both(network, nodes[3][0], spurC0, "spurC_0", 50.0);
		both(network, spurC0, spurC1, "spurC_1", 50.0);

		// a disconnected island far to the east, inside a hamlet radius but not reachable by the depot
		Node a = NetworkUtils.createAndAddNode(network, Id.createNodeId("i0"), new Coord(X0 + 5000.0, Y0));
		Node b = NetworkUtils.createAndAddNode(network, Id.createNodeId("i1"), new Coord(X0 + 5100.0, Y0));
		Node c = NetworkUtils.createAndAddNode(network, Id.createNodeId("i2"), new Coord(X0 + 5100.0, Y0 + 100.0));
		both(network, a, b, "island_a", 30.0);
		both(network, b, c, "island_b", 30.0);
		return network;
	}

	private static void both(Network network, Node from, Node to, String id, double speedKmh) {
		for (int direction = 0; direction < 2; direction++) {
			Node f = direction == 0 ? from : to;
			Node t = direction == 0 ? to : from;
			Link link = NetworkUtils.createAndAddLink(network, Id.createLinkId(id + "_" + direction), f, t, 100.0,
					speedKmh / 3.6, 1000.0, 1.0);
			link.setAllowedModes(Set.of("car"));
		}
	}

	@Before
	public void setUp() {
		network = buildNetwork();
		depot = Id.createLinkId("h7_7_0");

		config = new DrtPtConfigGroup();
		// town centre in the middle of the grid, a village near the north-east corner, a hamlet on the island
		config.townCentres = (X0 + 700) + "," + (Y0 + 700) + ";" + (X0 + 5050) + "," + (Y0 + 50);
		config.corridorCentres = (X0 + 1300) + "," + (Y0 + 1300);
		config.townRadius = 1100.0;
		config.villageCoreRadius = 300.0;

		anchors = new ArrayList<>();
		anchors.add(new Anchor("Avenches, gare", "8570514", new Coord(X0 + 700, Y0 + 750), Id.createLinkId("h7_7_0"),
				List.of("8570514:0:1.link:a", "8570514:0:2.link:b"), DrtStopGenerator.KIND_FORMER));
		anchors.add(new Anchor("Avenches, Joli-Val", "8583517", new Coord(X0 + 300, Y0 + 300), Id.createLinkId("h3_3_0"),
				List.of("8583517:0:1.link:c"), DrtStopGenerator.KIND_FORMER));
		// named like a town stop, but located in the village: the group must follow the location
		anchors.add(new Anchor("Avenches, Haras", "8570515", new Coord(X0 + 1300, Y0 + 1300), Id.createLinkId("h13_13_0"),
				List.of("8570515:0:1.link:d"), DrtStopGenerator.KIND_FORMER));

		schools = new ArrayList<>();
		// next to the first anchor: no stop of its own
		schools.add(new Anchor("School near the station", "0", new Coord(X0 + 720, Y0 + 770), null, List.of(),
				DrtStopGenerator.KIND_EDUCATION));
		schools.add(new Anchor("School in the west", "0", new Coord(X0 + 100, Y0 + 900), null, List.of(),
				DrtStopGenerator.KIND_EDUCATION));

		// 80 homes spread over the town area, a few of them on the unreachable island
		Random random = new Random(42);
		homes = new ArrayList<>();
		for (int i = 0; i < 80; i++) {
			homes.add(new Home("h" + i, new Coord(X0 + 100 + random.nextDouble() * 1200,
					Y0 + 100 + random.nextDouble() * 1200), null));
		}
		homes.add(new Home("island1", new Coord(X0 + 5050, Y0 + 20), null));
		// cluster A: 6 homes that only the 50 km/h spur reaches (at least 5, so the repair pass serves them)
		double[][] clusterA = { { 270, 1640 }, { 330, 1640 }, { 300, 1690 }, { 270, 1560 }, { 330, 1560 }, { 300, 1600 } };
		for (int i = 0; i < clusterA.length; i++) {
			homes.add(new Home("A" + i, new Coord(X0 + clusterA[i][0], Y0 + clusterA[i][1]), null));
		}
		// cluster C: 3 homes on the other spur (fewer than 5, so they stay uncovered)
		double[][] clusterC = { { 270, -150 }, { 330, -150 }, { 300, -170 } };
		for (int i = 0; i < clusterC.length; i++) {
			homes.add(new Home("C" + i, new Coord(X0 + clusterC[i][0], Y0 + clusterC[i][1]), null));
		}

		generator = new DrtStopGenerator(config);
		result = generator.generate(network, depot, anchors, schools, homes);
	}

	@Test
	public void allAnchorsAreIncludedAndFormerStopsAreMapped() {
		Set<String> names = new HashSet<>();
		for (Stop stop : result.stops) {
			if (DrtStopGenerator.KIND_FORMER.equals(stop.kind())) {
				names.add(stop.name());
			}
		}
		assertEquals(Set.of("Avenches, gare", "Avenches, Joli-Val", "Avenches, Haras"), names);
		assertEquals(3, result.anchorsPlaced);

		// every former facility of every anchor is mapped to a stop that exists
		Set<String> stopIds = new HashSet<>();
		result.stops.forEach(s -> stopIds.add(s.id()));
		for (Anchor anchor : anchors) {
			for (String former : anchor.formerIds()) {
				assertNotNull("former stop " + former + " not mapped", result.formerToStop.get(former));
				assertTrue(stopIds.contains(result.formerToStop.get(former)));
			}
		}
		// the two facilities merged into the station anchor point to the same stop
		assertEquals(result.formerToStop.get("8570514:0:1.link:a"), result.formerToStop.get("8570514:0:2.link:b"));
	}

	@Test
	public void schoolsGetAStopUnlessAnotherStopIsClose() {
		Set<String> schoolsWithStop = new HashSet<>();
		for (Stop stop : result.stops) {
			if (DrtStopGenerator.KIND_EDUCATION.equals(stop.kind())) {
				schoolsWithStop.add(stop.name());
			}
		}
		assertEquals(Set.of("School in the west"), schoolsWithStop);
	}

	@Test
	public void noTwoStopsShareALinkAndEveryLinkIsConnectedToTheDepot() {
		Set<Id<Link>> links = new HashSet<>();
		for (Stop stop : result.stops) {
			assertTrue("two stops on link " + stop.link(), links.add(stop.link()));
		}

		// independent check of the connectivity with MATSim's own network cleaner
		Network cleaned = buildNetwork();
		new NetworkCleaner().run(cleaned);
		assertTrue(cleaned.getLinks().containsKey(depot));
		for (Stop stop : result.stops) {
			assertTrue("stop " + stop.id() + " is not in the depot's component",
					cleaned.getLinks().containsKey(stop.link()));
			assertFalse(stop.link().toString().startsWith("island"));
		}
		assertTrue("the island links should have been reported", result.eligibleLinksNotConnected > 0);
	}

	@Test
	public void infillIsOnSlowLinksExceptFlaggedRepairStops() {
		for (Stop stop : result.stops) {
			if (DrtStopGenerator.KIND_INFILL.equals(stop.kind()) && !stop.needsMarking()) {
				Link link = network.getLinks().get(stop.link());
				assertTrue(link.getFreespeed() * 3.6 <= config.maxStopSpeedKmh + 1e-6);
			}
		}
	}

	@Test
	public void repairPassServesLargeClustersOnFastRoadsAndMarksThem() {
		List<Stop> marked = result.stops.stream().filter(Stop::needsMarking).toList();
		assertFalse("cluster A (6 homes) needs a stop on the spur", marked.isEmpty());
		for (Stop stop : marked) {
			Link link = network.getLinks().get(stop.link());
			// only the 50 km/h spur of cluster A, only in town, never a normal slow link
			assertEquals(50.0, link.getFreespeed() * 3.6, 1e-6);
			assertTrue(stop.link().toString().startsWith("spurA"));
			assertEquals(DrtStopGroups.TOWN, stop.group());
		}
		// the homes of cluster A are now covered
		for (int i = 0; i < homes.size(); i++) {
			if (homes.get(i).id().startsWith("A")) {
				assertTrue("home " + homes.get(i).id() + " at " + result.homeBeeline[i],
						result.homeBeeline[i] <= config.coverageRadius);
			}
		}
		// cluster C has only 3 homes: no stop on its spur, the homes stay uncovered
		for (Stop stop : result.stops) {
			assertFalse(stop.link().toString().startsWith("spurC"));
		}
		for (int i = 0; i < homes.size(); i++) {
			if (homes.get(i).id().startsWith("C")) {
				assertTrue(result.homeBeeline[i] > config.coverageRadius);
			}
		}
	}

	@Test
	public void theRepairPassCanBeSwitchedOffByTheClusterSize() {
		config.repairMinClusterHomes = 7; // cluster A has only 6 homes
		Result without = new DrtStopGenerator(config).generate(network, depot, anchors, schools, homes);
		assertEquals(0, without.stops.stream().filter(Stop::needsMarking).count());
	}

	// ---- destination anchors ----

	/** Homes only in the west half, so the east half has no infill and only destinations can bring stops there. */
	private List<Home> westHomes() {
		return homes.stream().filter(h -> h.coord().getX() < X0 + 600.0).toList();
	}

	private List<Destination> destinations() {
		List<Destination> list = new ArrayList<>();
		// D1: four locations of 2 visits each
		double[][] d1 = { { 1100, 1000 }, { 1130, 1010 }, { 1160, 1000 }, { 1120, 1040 } };
		for (int i = 0; i < d1.length; i++) {
			list.add(new Destination("work:D1_" + i, "work", new Coord(X0 + d1[i][0], Y0 + d1[i][1]), 2));
		}
		// D2: one location with 25 visits, D3: one location with 5 visits, 400 m from D2 so that no stop reaches both
		list.add(new Destination("shop:D2", "shop", new Coord(X0 + 1250, Y0 + 300), 25));
		list.add(new Destination("leisure:D3", "leisure", new Coord(X0 + 1250, Y0 + 700), 5));
		// D4: three locations that only the 50 km/h spur of the south reaches
		double[][] d4 = { { 270, -150 }, { 330, -150 }, { 300, -170 } };
		for (int i = 0; i < d4.length; i++) {
			list.add(new Destination("other:D4_" + i, "other", new Coord(X0 + d4[i][0], Y0 + d4[i][1]), 1));
		}
		return list;
	}

	private double distanceOf(Result r, String id) {
		for (int i = 0; i < r.destinations.size(); i++) {
			if (r.destinations.get(i).id().equals(id)) {
				return r.destinationDistance[i];
			}
		}
		throw new IllegalArgumentException(id);
	}

	@Test
	public void destinationClustersGetStopsByLocationsOrVisitsAndNotBelow() {
		List<Destination> destinations = destinations();
		Result without = generator.generate(network, depot, anchors, schools, westHomes());
		Result with = generator.generate(network, depot, anchors, schools, westHomes(), destinations);

		assertTrue(without.stops.size() < with.stops.size());

		// D1 (4 locations): every location is within the coverage radius of a stop now
		for (int i = 0; i < 4; i++) {
			assertTrue("D1_" + i, distanceOf(with, "work:D1_" + i) <= config.coverageRadius);
		}
		// D2 (one location, 25 visits >= destinationMinVisits) is served by visits alone
		assertTrue(distanceOf(with, "shop:D2") <= config.coverageRadius);
		// D3 (one location, 5 visits) is below both thresholds and stays uncovered
		assertTrue("D3 " + distanceOf(with, "leisure:D3"), distanceOf(with, "leisure:D3") > config.coverageRadius);

		// the number of destination stops: one for D2, one for D1, one for D4
		assertEquals(3, with.destinationStops);
		assertEquals(0, with.destinationClustersUnplaced);
	}

	@Test
	public void destinationClustersAreRankedByVisits() {
		Result with = generator.generate(network, depot, anchors, schools, westHomes(), destinations());
		List<Stop> destinationStops = with.stops.stream().filter(st -> DrtStopGenerator.KIND_DESTINATION.equals(st.kind()))
				.toList();
		assertEquals(destinationStops.stream().map(st -> st.name() + "@" + Math.round(st.coord().getX() - X0) + ","
				+ Math.round(st.coord().getY() - Y0) + " " + st.link()).toList().toString(), 3, destinationStops.size());

		// placed in the order D2 (25 visits), D1 (8 visits), D4 (3 visits)
		Coord d2 = new Coord(X0 + 1250, Y0 + 300);
		Coord d1 = new Coord(X0 + 1130, Y0 + 1020);
		Coord d4 = new Coord(X0 + 300, Y0 - 160);
		assertTrue(CoordUtils.calcEuclideanDistance(destinationStops.get(0).coord(), d2) <= config.coverageRadius);
		assertTrue(CoordUtils.calcEuclideanDistance(destinationStops.get(1).coord(), d1) <= config.coverageRadius + 60.0);
		assertTrue(destinationStops.get(2).link().toString().startsWith("spurC")
				|| CoordUtils.calcEuclideanDistance(destinationStops.get(2).coord(), d4) <= config.coverageRadius + 60.0);
	}

	@Test
	public void aDestinationClusterOnlyAFastSpurReachesGetsAMarkedStop() {
		Result with = generator.generate(network, depot, anchors, schools, westHomes(), destinations());

		Stop marked = with.stops.stream().filter(st -> DrtStopGenerator.KIND_DESTINATION.equals(st.kind()) && st.needsMarking())
				.findFirst().orElseThrow();
		assertTrue(marked.link().toString().startsWith("spurC"));
		assertEquals(50.0, network.getLinks().get(marked.link()).getFreespeed() * 3.6, 1e-6);
		assertEquals(DrtStopGroups.TOWN, marked.group());
		for (int i = 0; i < 3; i++) {
			assertTrue(distanceOf(with, "other:D4_" + i) <= config.coverageRadius);
		}

		// every other destination stop is on a slow link, and no link has two stops
		Set<Id<Link>> links = new HashSet<>();
		for (Stop stop : with.stops) {
			assertTrue(links.add(stop.link()));
			if (DrtStopGenerator.KIND_DESTINATION.equals(stop.kind()) && !stop.needsMarking()) {
				assertTrue(network.getLinks().get(stop.link()).getFreespeed() * 3.6 <= config.maxStopSpeedKmh + 1e-6);
			}
		}
	}

	@Test
	public void theVisitThresholdIsAConfigParameter() {
		config.destinationMinVisits = 30; // D2 has 25 visits
		Result with = new DrtStopGenerator(config).generate(network, depot, anchors, schools, westHomes(), destinations());
		assertTrue("D2 must stay uncovered", distanceOf(with, "shop:D2") > config.coverageRadius);
		assertEquals(2, with.destinationStops);

		config.destinationMinVisits = 20;
		config.destinationMinLocations = 5; // D1 has 4 and D4 has 3 locations
		Result strict = new DrtStopGenerator(config).generate(network, depot, anchors, schools, westHomes(), destinations());
		assertTrue(distanceOf(strict, "work:D1_0") > config.coverageRadius);
		assertEquals(1, strict.destinationStops); // only D2, by visits
	}

	@Test
	public void destinationCoverageIsReportedByTypeAndZone() {
		Result with = generator.generate(network, depot, anchors, schools, westHomes(), destinations());
		int locations = with.destinationCoverage.stream().mapToInt(DrtStopGenerator.DestinationCoverage::locations).sum();
		assertEquals(9, locations);
		var shop = with.destinationCoverage.stream().filter(c -> c.type().equals("shop")).findFirst().orElseThrow();
		assertEquals(1, shop.locations());
		assertEquals(1, shop.coveredLocations());
		assertEquals(25, shop.visits());
		var leisure = with.destinationCoverage.stream().filter(c -> c.type().equals("leisure")).findFirst().orElseThrow();
		assertEquals(0, leisure.coveredLocations());

		String summary = GenerateDrtStops.summary(config, with, anchors, schools, 2, 4, homes.size(), 21600.0, 75240.0);
		assertTrue(summary.contains("Destination coverage"));
		assertTrue(summary.contains("destination stops added"));
	}

	@Test
	public void moreStopsThanTheCapStopsTheRunAndAMissingTownCoverageFailsIt() {
		Result with = generator.generate(network, depot, anchors, schools, homes, destinations());
		config.maxStops = 1000;
		assertEquals(0, GenerateDrtStops.verdict(config, generator, with));

		config.maxStops = with.stops.size() - 1; // one stop too many: stop and report
		assertEquals(2, GenerateDrtStops.verdict(config, generator, with));

		config.maxStops = 1000;
		config.minTownCoverage = 1.01; // impossible
		assertEquals(3, GenerateDrtStops.verdict(config, new DrtStopGenerator(config), with));
	}

	@Test
	public void markingIsWrittenToTheOutputs() throws IOException {
		Path csv = folder.newFile("drt_stops.csv").toPath();
		GenerateDrtStops.writeStopsCsv(csv, result);
		List<String> lines = Files.readAllLines(csv);
		assertTrue(lines.get(0).contains("needs_marking"));
		long markedRows = lines.subList(1, lines.size()).stream().filter(l -> l.contains(",true,")).count();
		assertEquals(result.stops.stream().filter(Stop::needsMarking).count(), markedRows);

		String summary = GenerateDrtStops.summary(config, result, anchors, schools, 2, 4, homes.size(), 21600.0, 75240.0);
		assertTrue(summary.contains("stops that need marking"));
	}

	@Test
	public void nearestNeighbourSpacingOfInfillStopsIsInTheExpectedBand() {
		double[] spacing = result.infillNearestNeighbour;
		assertTrue("expected infill stops", spacing.length > 5);
		// never closer than minInfillDistance
		assertTrue("closest infill pair " + spacing[0], spacing[0] >= config.minInfillDistance - 1e-6);
		// the typical spacing is about stopSpacing
		double median = DrtStopGenerator.percentile(spacing, 0.5);
		assertTrue("median spacing " + median, median >= 75.0 && median <= 200.0);
	}

	@Test
	public void stopsAreGroupedByLocationNotByName() {
		Stop haras = result.stops.stream().filter(s -> s.name().equals("Avenches, Haras")).findFirst().orElseThrow();
		assertEquals(DrtStopGroups.CORRIDOR, haras.group());
		Stop gare = result.stops.stream().filter(s -> s.name().equals("Avenches, gare")).findFirst().orElseThrow();
		assertEquals(DrtStopGroups.TOWN, gare.group());
		// every stop within the village radius is corridor, every other one is town
		Coord village = new Coord(X0 + 1300, Y0 + 1300);
		for (Stop stop : result.stops) {
			boolean inVillage = CoordUtils.calcEuclideanDistance(stop.coord(), village) <= config.villageCoreRadius;
			if (inVillage) {
				assertEquals(DrtStopGroups.CORRIDOR, stop.group());
			}
		}
	}

	@Test
	public void townCoverageReachesTheThreshold() {
		DrtStopGenerator.Coverage town = result.coverage.get(DrtStopGroups.TOWN);
		assertNotNull("coverage must be computed for the town", town);
		assertTrue(town.homes > 30);
		assertTrue("town coverage " + town.share(), town.share() >= config.minTownCoverage);
		assertTrue(town.meanBeeline > 0.0 && town.meanWalking >= town.meanBeeline);
		generator.checkTownCoverage(result); // must not throw at the default threshold of 90%
	}

	@Test(expected = IllegalStateException.class)
	public void coverageBelowTheThresholdFails() {
		config.minTownCoverage = 1.01; // impossible
		new DrtStopGenerator(config).checkTownCoverage(result);
	}

	@Test
	public void coverageFiguresAreWritten() throws IOException {
		String summary = GenerateDrtStops.summary(config, result, anchors, schools, 2, 4, homes.size(), 21600.0, 75240.0);
		Path file = folder.newFile("summary.txt").toPath();
		Files.writeString(file, summary);

		String written = Files.readString(file);
		assertTrue(written.contains("Coverage of " + homes.size() + " homes"));
		assertTrue(written.contains("town"));
		assertTrue(written.contains("within radius (beeline)="));
		assertTrue(written.contains("walking mean="));
		assertTrue(written.contains("Spacing"));
		assertTrue(written.contains("ordered pairs"));
	}

	@Test
	public void stopGroupsCoverEveryStopExactlyOnce() throws IOException {
		Path file = folder.newFile("stop_groups.csv").toPath();
		GenerateDrtStops.writeStopGroups(file, result);

		List<String> lines = Files.readAllLines(file);
		assertEquals("stopFacilityId,group", lines.get(0));
		assertEquals(result.stops.size(), lines.size() - 1);

		Set<String> seen = new HashSet<>();
		for (String line : lines.subList(1, lines.size())) {
			String[] parts = line.split(",");
			assertTrue("duplicate stop " + parts[0], seen.add(parts[0]));
			assertTrue(parts[1].equals(DrtStopGroups.TOWN) || parts[1].equals(DrtStopGroups.CORRIDOR));
		}
		Set<String> expected = new HashSet<>();
		result.stops.forEach(s -> expected.add(s.id()));
		assertEquals(expected, seen);
	}

	@Test
	public void facilityFileHasLinksAndCoordinatesAndFareIds() throws IOException {
		Path file = folder.newFile("drt_stop_facilities.xml").toPath();
		GenerateDrtStops.writeFacilities(file, result);

		var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new TransitScheduleReader(scenario).readFile(file.toString());
		var facilities = scenario.getTransitSchedule().getFacilities();
		assertEquals(result.stops.size(), facilities.size());
		for (Stop stop : result.stops) {
			TransitStopFacility facility = facilities.get(Id.create(stop.id(), TransitStopFacility.class));
			assertNotNull(facility);
			assertEquals(stop.link(), facility.getLinkId());
			assertEquals(stop.coord().getX(), facility.getCoord().getX(), 0.01);
			// the fare zones are looked up by the first token of the id (the UIC number)
			assertTrue(stop.id().matches("^\\d+:drt\\d+\\.link:.+"));
		}
	}

	@Test
	public void mapFileHasTheLayers() throws IOException {
		Path file = folder.getRoot().toPath().resolve("drt_stops.gpkg");
		List<TransitStopFacility> former = new ArrayList<>();
		GenerateDrtStops.writeMap(file, MGC.getCRS("EPSG:2056"), result, homes, former, config.coverageRadius);

		assertTrue(Files.size(file) > 0);
		GeoPackage geoPackage = new GeoPackage(new File(file.toString()));
		try {
			Set<String> layers = new HashSet<>();
			geoPackage.features().forEach(entry -> layers.add(entry.getTableName()));
			assertTrue(layers.toString(), layers.containsAll(Set.of("stops", "eligible_links", "homes")));
		} finally {
			geoPackage.close();
		}
	}
}
