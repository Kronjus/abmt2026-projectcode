package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleSpecification;
import org.matsim.contrib.dvrp.fleet.FleetReader;
import org.matsim.contrib.dvrp.fleet.FleetSpecification;
import org.matsim.contrib.dvrp.fleet.FleetSpecificationImpl;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.core.network.NetworkUtils;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.Vehicles;
import org.matsim.vehicles.VehicleUtils;

public class TestPrepareDrtPtScenario {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private final TransitScheduleFactory factory = new TransitScheduleFactoryImpl();

	private TransitStopFacility stop(TransitSchedule schedule, String id, String name, String link) {
		TransitStopFacility facility = factory.createTransitStopFacility(Id.create(id, TransitStopFacility.class),
				new Coord(0, 0), false);
		facility.setName(name);
		facility.setLinkId(Id.createLinkId(link));
		schedule.addStopFacility(facility);
		return facility;
	}

	private void addLine(TransitSchedule schedule, Vehicles vehicles, VehicleType type, String lineId, String name,
			List<TransitStopFacility> stops, String vehicleId, double departure) {
		TransitLine line = factory.createTransitLine(Id.create(lineId, TransitLine.class));
		line.setName(name);

		List<TransitRouteStop> routeStops = new java.util.ArrayList<>();
		double offset = 0.0;
		for (TransitStopFacility facility : stops) {
			routeStops.add(factory.createTransitRouteStop(facility, offset, offset));
			offset += 120.0;
		}

		// SwissRailRaptor needs a network route on every transit route
		var networkRoute = org.matsim.core.population.routes.RouteUtils.createLinkNetworkRouteImpl(
				stops.get(0).getLinkId(), List.of(), stops.get(stops.size() - 1).getLinkId());
		TransitRoute route = factory.createTransitRoute(Id.create(lineId + "_r", TransitRoute.class), networkRoute,
				routeStops, "pt");

		Vehicle vehicle = vehicles.getVehicles().get(Id.createVehicleId(vehicleId));
		if (vehicle == null) {
			vehicle = vehicles.getFactory().createVehicle(Id.createVehicleId(vehicleId), type);
			vehicles.addVehicle(vehicle);
		}

		Departure dep = factory.createDeparture(Id.create(lineId + "_d", Departure.class), departure);
		dep.setVehicleId(vehicle.getId());
		route.addDeparture(dep);
		line.addRoute(route);
		schedule.addTransitLine(line);
	}

	private Network network() {
		Network network = NetworkUtils.createNetwork();
		var a = NetworkUtils.createAndAddNode(network, Id.createNodeId("a"), new Coord(0, 0));
		var b = NetworkUtils.createAndAddNode(network, Id.createNodeId("b"), new Coord(100, 0));
		Link link = NetworkUtils.createAndAddLink(network, Id.createLinkId("gareLink"), a, b, 100.0, 10.0, 1000.0, 1.0);
		link.setAllowedModes(Set.of("car"));
		return network;
	}

	@Test
	public void removesLinesByNameKeepsStopsAndSharedVehicles() throws IOException {
		TransitSchedule schedule = factory.createTransitSchedule();
		Vehicles vehicles = VehicleUtils.createVehiclesContainer();
		VehicleType type = VehicleUtils.createVehicleType(Id.create("bus", VehicleType.class));
		vehicles.addVehicleType(type);

		TransitStopFacility gare = stop(schedule, "gare", "Avenches, gare", "gareLink");
		TransitStopFacility joliVal = stop(schedule, "jv", "Avenches, Joli-Val", "l2");
		TransitStopFacility cudrefin = stop(schedule, "cud", "Cudrefin, camping", "l3");
		TransitStopFacility fribourg = stop(schedule, "fr", "Fribourg, gare", "l4");

		// ids deliberately do not contain the name as a token alone, as in the real schedule
		addLine(schedule, vehicles, type, "92-533-j26-1", "533", List.of(joliVal, gare), "v533", 6 * 3600.0);
		addLine(schedule, vehicles, type, "96-239-j26-1", "540", List.of(gare, cudrefin), "v540", 7 * 3600.0);
		addLine(schedule, vehicles, type, "92-535-j26-1", "535", List.of(gare, fribourg), "v535", 8 * 3600.0);

		PrepareDrtPtScenario.RemovedLines removed = PrepareDrtPtScenario.removeLines(schedule, vehicles,
				Set.of("533", "540"));

		// lines gone, other line kept
		assertEquals(1, schedule.getTransitLines().size());
		assertTrue(schedule.getTransitLines().containsKey(Id.create("92-535-j26-1", TransitLine.class)));
		assertEquals(Set.of(Id.create("92-533-j26-1", TransitLine.class), Id.create("96-239-j26-1", TransitLine.class)),
				removed.lineIds);

		// all four facilities survive, including the ones only the removed lines used
		assertEquals(4, schedule.getFacilities().size());
		assertNotNull(schedule.getFacilities().get(Id.create("cud", TransitStopFacility.class)));
		assertEquals(3, removed.stopFacilities.size());

		// removed vehicles are gone, the remaining line's vehicle is kept
		assertFalse(vehicles.getVehicles().containsKey(Id.createVehicleId("v533")));
		assertFalse(vehicles.getVehicles().containsKey(Id.createVehicleId("v540")));
		assertTrue(vehicles.getVehicles().containsKey(Id.createVehicleId("v535")));

		// service window of the removed lines: 06:00 to 07:00 plus 120 s of ride
		assertEquals(6 * 3600.0, removed.firstDeparture, 1e-9);
		assertEquals(7 * 3600.0 + 120.0, removed.lastArrival, 1e-9);
	}

	@Test(expected = IllegalStateException.class)
	public void failsWhenALineNameIsMissing() {
		TransitSchedule schedule = factory.createTransitSchedule();
		Vehicles vehicles = VehicleUtils.createVehiclesContainer();
		PrepareDrtPtScenario.removeLines(schedule, vehicles, Set.of("533"));
	}

	@Test
	public void stopGroupsSplitTownAndCorridor() throws IOException {
		TransitSchedule schedule = factory.createTransitSchedule();
		TransitStopFacility gare = stop(schedule, "gare", "Avenches, gare", "l1");
		TransitStopFacility cud = stop(schedule, "cud", "Cudrefin, camping", "l2");
		TransitStopFacility vlg = stop(schedule, "vlg", "Villars-le-Grand, village", "l3");

		PrepareDrtPtScenario.RemovedLines removed = new PrepareDrtPtScenario.RemovedLines();
		removed.stopFacilities.put(gare.getId(), gare);
		removed.stopFacilities.put(cud.getId(), cud);
		removed.stopFacilities.put(vlg.getId(), vlg);

		Path csv = folder.newFile("stop_groups.csv").toPath();
		PrepareDrtPtScenario.writeStopGroups(csv, removed,
				List.of("Villars-le-Grand", "Chabrey", "Champmartin", "Cudrefin"));

		List<String> lines = Files.readAllLines(csv);
		assertEquals("stopFacilityId,group", lines.get(0));
		assertEquals("gare,town", lines.get(1));
		assertEquals("cud,corridor", lines.get(2));
		assertEquals("vlg,corridor", lines.get(3));
	}

	@Test
	public void fleetFileHasRequestedVehiclesAndServiceHours() throws IOException {
		File out = new File(folder.getRoot(), "drt_vehicles.xml.gz");
		PrepareDrtPtScenario.writeFleet(out.toPath(), network(), Id.createLinkId("gareLink"), 3, 8, 21600.0,
				72000.0, "drtpt_");

		FleetSpecification fleet = new FleetSpecificationImpl();
		new FleetReader(fleet, new IntegerLoadType("passengers")).parse(out.toURI().toURL());

		assertEquals(3, fleet.getVehicleSpecifications().size());
		for (DvrpVehicleSpecification vehicle : fleet.getVehicleSpecifications().values()) {
			assertEquals(Id.createLinkId("gareLink"), vehicle.getStartLinkId());
			assertEquals(21600.0, vehicle.getServiceBeginTime(), 1e-9);
			assertEquals(72000.0, vehicle.getServiceEndTime(), 1e-9);
		}
	}

	private Object[] scheduleWithTransfers() {
		TransitSchedule schedule = factory.createTransitSchedule();
		Vehicles vehicles = VehicleUtils.createVehiclesContainer();
		VehicleType type = VehicleUtils.createVehicleType(Id.create("bus", VehicleType.class));
		vehicles.addVehicleType(type);

		TransitStopFacility gare = stop(schedule, "gare", "Avenches, gare", "gareLink");
		TransitStopFacility joliVal = stop(schedule, "jv", "Avenches, Joli-Val", "l2");
		TransitStopFacility cudrefin = stop(schedule, "cud", "Cudrefin, camping", "l3");
		TransitStopFacility fribourg = stop(schedule, "fr", "Fribourg, gare", "l4");

		addLine(schedule, vehicles, type, "92-533-j26-1", "533", List.of(joliVal, gare), "v533", 6 * 3600.0);
		addLine(schedule, vehicles, type, "96-239-j26-1", "540", List.of(gare, cudrefin), "v540", 7 * 3600.0);
		addLine(schedule, vehicles, type, "92-535-j26-1", "535", List.of(gare, fribourg), "v535", 8 * 3600.0);

		// two relations touch stops that only the removed lines serve, one does not
		schedule.getMinimalTransferTimes().set(joliVal.getId(), gare.getId(), 60.0);
		schedule.getMinimalTransferTimes().set(gare.getId(), cudrefin.getId(), 90.0);
		schedule.getMinimalTransferTimes().set(gare.getId(), fribourg.getId(), 120.0);
		return new Object[] { schedule, vehicles };
	}

	@Test
	public void transferTimesOfUnservedStopsAreRemovedAndRecorded() {
		Object[] input = scheduleWithTransfers();
		TransitSchedule schedule = (TransitSchedule) input[0];
		Vehicles vehicles = (Vehicles) input[1];

		PrepareDrtPtScenario.RemovedLines removed = PrepareDrtPtScenario.removeLines(schedule, vehicles,
				Set.of("533", "540"));

		assertEquals(2, removed.transferTimes.size());
		assertEquals(Set.of("jv->gare@60.0", "gare->cud@90.0"), removed.transferTimes.stream()
				.map(t -> t.from() + "->" + t.to() + "@" + t.seconds()).collect(java.util.stream.Collectors.toSet()));

		// the relation between two served stops stays
		var mtt = schedule.getMinimalTransferTimes();
		assertEquals(120.0, mtt.get(Id.create("gare", TransitStopFacility.class),
				Id.create("fr", TransitStopFacility.class)), 1e-9);
		assertTrue(Double.isNaN(mtt.get(Id.create("jv", TransitStopFacility.class),
				Id.create("gare", TransitStopFacility.class))));
	}

	@Test
	public void raptorCannotBeBuiltBeforeButCanAfterTheRemoval() {
		var raptorConfig = ch.sbb.matsim.routing.pt.raptor.RaptorUtils
				.createStaticConfig(org.matsim.core.config.ConfigUtils.createConfig());
		// SwissRailRaptor reads the length of every route link, so the stop links must exist
		Network network = NetworkUtils.createNetwork();
		var first = NetworkUtils.createAndAddNode(network, Id.createNodeId("n0"), new Coord(0, 0));
		int index = 1;
		for (String linkId : List.of("gareLink", "l2", "l3", "l4")) {
			var next = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + index), new Coord(100 * index, 0));
			Link link = NetworkUtils.createAndAddLink(network, Id.createLinkId(linkId), first, next, 100.0, 10.0,
					1000.0, 1.0);
			link.setAllowedModes(Set.of("car", "pt"));
			first = next;
			index++;
		}

		// Without the fix a relation to a stop that no route serves makes SwissRailRaptor fail.
		Object[] broken = scheduleWithTransfers();
		TransitSchedule brokenSchedule = (TransitSchedule) broken[0];
		Vehicles brokenVehicles = (Vehicles) broken[1];
		brokenSchedule.removeTransitLine(
				brokenSchedule.getTransitLines().get(Id.create("96-239-j26-1", TransitLine.class)));
		boolean failed = false;
		try {
			ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorData.create(brokenSchedule, brokenVehicles, raptorConfig,
					network, new ch.sbb.matsim.routing.pt.raptor.OccupancyData());
		} catch (NullPointerException e) {
			// the failure documented in NOTES_discovery.md, not any other NullPointerException
			failed = e.getStackTrace()[0].getMethodName().equals("calculateRouteStopTransfers");
			if (!failed) {
				throw e;
			}
		}
		assertTrue("expected the documented SwissRailRaptor failure", failed);

		// With the preparation step the data can be built.
		Object[] input = scheduleWithTransfers();
		TransitSchedule schedule = (TransitSchedule) input[0];
		Vehicles vehicles = (Vehicles) input[1];
		PrepareDrtPtScenario.removeLines(schedule, vehicles, Set.of("533", "540"));
		ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorData data = ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorData
				.create(schedule, vehicles, raptorConfig, network, new ch.sbb.matsim.routing.pt.raptor.OccupancyData());
		assertNotNull(data);
	}

	@Test
	public void coarsePeriodsHaveTheSameNumberOfRemovedDepartures() throws IOException {
		PrepareDrtPtScenario.RemovedLines removed = new PrepareDrtPtScenario.RemovedLines();
		// 40 departures, one every 20 minutes from 06:00
		for (int i = 0; i < 40; i++) {
			removed.departureTimes.add(6 * 3600.0 + 1200.0 * i);
		}
		removed.firstDeparture = 6 * 3600.0;
		removed.lastArrival = 20 * 3600.0;

		List<Double> boundaries = PrepareDrtPtScenario.periodBoundaries(removed, 4);
		assertEquals(3, boundaries.size());
		// quartiles of the 40 departures: the 11th, 21st and 31st departure
		assertEquals(6 * 3600.0 + 1200.0 * 10, boundaries.get(0), 1e-9);
		assertEquals(6 * 3600.0 + 1200.0 * 20, boundaries.get(1), 1e-9);
		assertEquals(6 * 3600.0 + 1200.0 * 30, boundaries.get(2), 1e-9);

		Path file = folder.newFile("service_periods.csv").toPath();
		PrepareDrtPtScenario.writeServicePeriods(file, removed, 4);
		List<String> lines = Files.readAllLines(file);
		assertEquals(5, lines.size());
		for (String line : lines.subList(1, lines.size())) {
			assertEquals("10", line.split(",")[3]);
		}
	}

	@Test(expected = IllegalArgumentException.class)
	public void fleetRejectsDepotThatIsNotInTheNetwork() {
		PrepareDrtPtScenario.writeFleet(new File(folder.getRoot(), "x.xml.gz").toPath(), network(),
				Id.createLinkId("missing"), 1, 8, 0.0, 1.0, "drtpt_");
	}
}
