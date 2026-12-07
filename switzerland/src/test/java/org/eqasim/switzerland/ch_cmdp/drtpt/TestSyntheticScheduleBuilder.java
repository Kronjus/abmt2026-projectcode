package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eqasim.switzerland.ch_cmdp.drtpt.PrepareDrtPtScenario.TransferTime;
import org.eqasim.switzerland.ch_cmdp.drtpt.SyntheticScheduleBuilder.DrtStop;
import org.eqasim.switzerland.ch_cmdp.drtpt.SyntheticScheduleBuilder.Result;
import org.junit.Before;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.facilities.ActivityFacility;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;
import org.matsim.vehicles.Vehicles;

import ch.sbb.matsim.routing.pt.raptor.DefaultRaptorInVehicleCostCalculator;
import ch.sbb.matsim.routing.pt.raptor.DefaultRaptorIntermodalAccessEgress;
import ch.sbb.matsim.routing.pt.raptor.DefaultRaptorParametersForPerson;
import ch.sbb.matsim.routing.pt.raptor.DefaultRaptorStopFinder;
import ch.sbb.matsim.routing.pt.raptor.DefaultRaptorTransferCostCalculator;
import ch.sbb.matsim.routing.pt.raptor.LeastCostRaptorRouteSelector;
import ch.sbb.matsim.routing.pt.raptor.OccupancyData;
import ch.sbb.matsim.routing.pt.raptor.RaptorUtils;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptor;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorData;

/** Step 2 acceptance tests: the static pseudo schedule and the routing copy. */
public class TestSyntheticScheduleBuilder {
	private final TransitScheduleFactory factory = new TransitScheduleFactoryImpl();

	private Network network;
	private TransitSchedule base;
	private Vehicles baseVehicles;
	private List<DrtStop> stops;
	private TransitStopFacility d0, d1, d2, d3;
	private DrtPtConfigGroup config;
	private Config matsimConfig;

	private TransitStopFacility facility(String id, String name, double x, String link) {
		TransitStopFacility facility = factory.createTransitStopFacility(Id.create(id, TransitStopFacility.class),
				new Coord(x, 0.0), false);
		facility.setName(name);
		facility.setLinkId(Id.createLinkId(link));
		return facility;
	}

	@Before
	public void setUp() {
		// a straight road along x, 6 nodes 200 m apart, links in both directions
		network = NetworkUtils.createNetwork();
		Node[] nodes = new Node[7];
		for (int i = 0; i < nodes.length; i++) {
			nodes[i] = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + i), new Coord(200.0 * i, 0.0));
		}
		for (int i = 0; i < 6; i++) {
			Link f = NetworkUtils.createAndAddLink(network, Id.createLinkId("f" + i), nodes[i], nodes[i + 1], 200.0, 8.33,
					1000.0, 1.0);
			Link b = NetworkUtils.createAndAddLink(network, Id.createLinkId("b" + i), nodes[i + 1], nodes[i], 200.0, 8.33,
					1000.0, 1.0);
			f.setAllowedModes(java.util.Set.of("car", "pt"));
			b.setAllowedModes(java.util.Set.of("car", "pt"));
		}

		// base schedule: a train between the station and a far stop, and two former bus stops (unserved now)
		base = factory.createTransitSchedule();
		baseVehicles = VehicleUtils.createVehiclesContainer();
		VehicleType type = VehicleUtils.createVehicleType(Id.create("bus", VehicleType.class));
		baseVehicles.addVehicleType(type);

		TransitStopFacility trainGare = facility("8570514:train", "Avenches, gare (train)", 150.0, "f0");
		TransitStopFacility trainFar = facility("8500000:far", "Payerne", 1100.0, "f5");
		TransitStopFacility formerA = facility("8583517:0:1.link:f2", "Avenches, Joli-Val", 500.0, "f2");
		TransitStopFacility formerB = facility("8583520:0:1.link:f4", "Avenches, route du Lac", 900.0, "f4");
		for (TransitStopFacility f : List.of(trainGare, trainFar, formerA, formerB)) {
			base.addStopFacility(f);
		}
		TransitLine train = factory.createTransitLine(Id.create("train", TransitLine.class));
		var route = factory.createTransitRoute(Id.create("train_r", TransitRoute.class),
				RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId("f0"), List.of(), Id.createLinkId("f5")),
				List.of(factory.createTransitRouteStop(trainGare, 0, 0), factory.createTransitRouteStop(trainFar, 900, 900)),
				"rail");
		Vehicle trainVehicle = baseVehicles.getFactory().createVehicle(Id.createVehicleId("v_train"), type);
		baseVehicles.addVehicle(trainVehicle);
		Departure departure = factory.createDeparture(Id.create("train_d", Departure.class), 8 * 3600.0);
		departure.setVehicleId(trainVehicle.getId());
		route.addDeparture(departure);
		train.addRoute(route);
		base.addTransitLine(train);

		// the DRT stops: new facilities with ids that start with the UIC number
		d0 = facility("8570514:drt0.link:f0", "Avenches, gare", 100.0, "f0");
		d1 = facility("8583517:drt1.link:f2", "Avenches, Joli-Val", 500.0, "f2");
		d2 = facility("8583520:drt2.link:f4", "Avenches, route du Lac", 900.0, "f4");
		d3 = facility("8583520:drt3.link:f5", "DRT town 3", 1100.0, "f5"); // 200 m from d2: walkable
		stops = new ArrayList<>();
		for (TransitStopFacility f : List.of(d0, d1, d2, d3)) {
			stops.add(new DrtStop(f, DrtStopGroups.TOWN));
		}

		config = new DrtPtConfigGroup();
		config.priorWaitMinutes = 5.0;
		config.detourFactor = 1.3;
		config.minPairDistance = 300.0;
		config.garePaddingMinutes = 5.0;
		config.garePaddingStopName = "Avenches, gare";
		config.periodBoundaries = "30600,45000,59400";

		matsimConfig = ConfigUtils.createConfig();
		matsimConfig.transitRouter().setSearchRadius(400.0);
		matsimConfig.transitRouter().setExtensionRadius(400.0);
		matsimConfig.transitRouter().setMaxBeelineWalkConnectionDistance(300.0);
	}

	private SyntheticScheduleBuilder.Times prior() {
		return SyntheticScheduleBuilder.prior(config, (from, to) -> CoordUtils.calcEuclideanDistance(from.getCoord(), to.getCoord()) / 8.33);
	}

	private Result build(List<TransferTime> removed, Map<String, String> formerToStop) {
		return SyntheticScheduleBuilder.build(base, baseVehicles, stops, prior(), formerToStop, removed, config, 21600.0,
				75240.0);
	}

	private TransitLine syntheticLine(Result result, TransitStopFacility from, TransitStopFacility to) {
		return result.routingSchedule.getTransitLines()
				.get(Id.create("drtsyn_" + from.getId() + "_" + to.getId(), TransitLine.class));
	}

	@Test
	public void oneLinePerOrderedPairAboveTheMinimumDistance() {
		Result result = build(List.of(), Map.of());
		// 4 stops give 12 ordered pairs; d2 and d3 are 200 m apart, so 2 pairs are walkable
		assertEquals(10, result.lines);
		assertEquals(2, result.shortPairsSkipped);
		assertNotNull(syntheticLine(result, d0, d1));
		assertNotNull(syntheticLine(result, d1, d0));
		assertEquals(null, syntheticLine(result, d2, d3));
		assertEquals(null, syntheticLine(result, d3, d2));
	}

	@Test
	public void headwayIsTwiceTheWaitAndDeparturesFollowThePeriods() {
		Result result = build(List.of(), Map.of());
		TransitRoute route = syntheticLine(result, d1, d2).getRoutes().values().iterator().next();

		// W = 5 min, so a departure every 10 min within each period. The periods 21600-30600, 30600-45000, 45000-59400
		// and 59400-75240 hold at most 15 + 24 + 24 + 27 = 90 departures, a pair-specific phase can remove one per period
		List<Double> times = route.getDepartures().values().stream().map(Departure::getDepartureTime).sorted().toList();
		assertTrue("departures " + times.size(), times.size() >= 86 && times.size() <= 90);
		assertTrue(times.get(0) >= 21600.0 && times.get(0) < 21600.0 + 600.0);
		assertTrue(times.get(times.size() - 1) < 75240.0);
		// inside a period consecutive departures are exactly one headway (twice the wait) apart
		assertEquals(600.0, times.get(1) - times.get(0), 1e-9);

		long total = result.routingSchedule.getTransitLines().values().stream()
				.filter(l -> SyntheticScheduleBuilder.SyntheticIds.isSynthetic(l.getId()))
				.mapToLong(l -> l.getRoutes().values().iterator().next().getDepartures().size()).sum();
		assertEquals(total, result.departures);
	}

	@Test
	public void thePhaseIsReproducibleFromThePairId() {
		double phase = SyntheticScheduleBuilder.phase("drtsyn_a_b", 2, 600.0);
		assertEquals(phase, SyntheticScheduleBuilder.phase("drtsyn_a_b", 2, 600.0), 0.0);
		assertTrue(phase >= 0.0 && phase < 600.0);
		assertTrue(SyntheticScheduleBuilder.phase("drtsyn_a_b", 2, 600.0) != SyntheticScheduleBuilder.phase("drtsyn_c_d", 2, 600.0)
				|| SyntheticScheduleBuilder.phase("drtsyn_a_b", 3, 600.0) != SyntheticScheduleBuilder.phase("drtsyn_c_d", 3, 600.0));

		// two builds give exactly the same departures, in every line
		Result first = build(List.of(), Map.of());
		Result second = build(List.of(), Map.of());
		assertEquals(first.departures, second.departures);
		for (TransitLine line : first.routingSchedule.getTransitLines().values()) {
			if (!SyntheticScheduleBuilder.SyntheticIds.isSynthetic(line.getId())) {
				continue;
			}
			List<Double> a = line.getRoutes().values().iterator().next().getDepartures().values().stream()
					.map(Departure::getDepartureTime).sorted().toList();
			List<Double> b = second.routingSchedule.getTransitLines().get(line.getId()).getRoutes().values().iterator().next()
					.getDepartures().values().stream().map(Departure::getDepartureTime).sorted().toList();
			assertEquals(a, b);
		}
	}

	@Test
	public void theDeparturesOfDifferentPairsAreNotSynchronised() {
		Result result = build(List.of(), Map.of());
		long distinctFirstDepartures = result.routingSchedule.getTransitLines().values().stream()
				.filter(l -> SyntheticScheduleBuilder.SyntheticIds.isSynthetic(l.getId()))
				.map(l -> l.getRoutes().values().iterator().next().getDepartures().values().stream()
						.mapToDouble(Departure::getDepartureTime).min().orElseThrow())
				.distinct().count();
		assertTrue("phases " + distinctFirstDepartures, distinctFirstDepartures >= 4);
	}

	@Test
	public void rideTimeIsFreeFlowTimeTimesTheDetourFactorAndLegsToTheStationArePadded() {
		Result result = build(List.of(), Map.of());

		// d1 -> d2: 400 m at 8.33 m/s = 48.02 s free flow, but never below 60 s
		TransitRoute normal = syntheticLine(result, d1, d2).getRoutes().values().iterator().next();
		double ride = normal.getStops().get(1).getArrivalOffset().seconds();
		assertEquals(Math.max(60.0, 400.0 / 8.33 * 1.3), ride, 1e-6);

		// d2 -> d0 ends at the station: 800 m, plus 5 minutes of padding
		TransitRoute toStation = syntheticLine(result, d2, d0).getRoutes().values().iterator().next();
		assertEquals(800.0 / 8.33 * 1.3 + 300.0, toStation.getStops().get(1).getArrivalOffset().seconds(), 1e-6);

		// the same distance away from the station is not padded
		TransitRoute fromStation = syntheticLine(result, d0, d2).getRoutes().values().iterator().next();
		assertEquals(800.0 / 8.33 * 1.3, fromStation.getStops().get(1).getArrivalOffset().seconds(), 1e-6);
	}

	@Test
	public void theBaseScheduleAndItsVehiclesAreNeverChanged() {
		int lines = base.getTransitLines().size();
		int facilities = base.getFacilities().size();
		int vehicles = baseVehicles.getVehicles().size();

		Result result = build(List.of(), Map.of());

		assertEquals(lines, base.getTransitLines().size());
		assertEquals(facilities, base.getFacilities().size());
		assertEquals(vehicles, baseVehicles.getVehicles().size());
		for (TransitLine line : base.getTransitLines().values()) {
			assertFalse(SyntheticScheduleBuilder.SyntheticIds.isSynthetic(line.getId()));
		}
		for (var routes : base.getTransitLines().values()) {
			routes.getRoutes().keySet().forEach(id -> assertFalse(SyntheticScheduleBuilder.SyntheticIds.isSynthetic(id)));
		}

		// the routing copy has the base plus the synthetic lines and the DRT facilities
		assertEquals(lines + 10, result.routingSchedule.getTransitLines().size());
		assertEquals(facilities + 4, result.routingSchedule.getFacilities().size());
		assertEquals(vehicles + 10, result.vehicles.getVehicles().size());
		long synthetic = result.routingSchedule.getTransitLines().keySet().stream()
				.filter(SyntheticScheduleBuilder.SyntheticIds::isSynthetic).count();
		assertEquals(10, synthetic);
	}

	@Test
	public void removedTransferRelationsAreMappedToTheDrtStopsAndReadded() {
		// former Joli-Val (d1) to the train station, and former Joli-Val to the former route du Lac stop (d2)
		List<TransferTime> removed = List.of( //
				new TransferTime(Id.create("8583517:0:1.link:f2", TransitStopFacility.class),
						Id.create("8570514:train", TransitStopFacility.class), 60.0),
				new TransferTime(Id.create("8583517:0:1.link:f2", TransitStopFacility.class),
						Id.create("8583520:0:1.link:f4", TransitStopFacility.class), 30.0),
				// a former stop that has no DRT stop and is not served: dropped
				new TransferTime(Id.create("unmapped", TransitStopFacility.class),
						Id.create("8570514:train", TransitStopFacility.class), 45.0));
		Map<String, String> formerToStop = Map.of("8583517:0:1.link:f2", d1.getId().toString(), "8583520:0:1.link:f4",
				d2.getId().toString());

		Result result = build(removed, formerToStop);

		assertEquals(2, result.transfersReadded);
		var mtt = result.routingSchedule.getMinimalTransferTimes();
		assertEquals(60.0, mtt.get(d1.getId(), Id.create("8570514:train", TransitStopFacility.class)), 1e-9);
		assertEquals(30.0, mtt.get(d1.getId(), d2.getId()), 1e-9);
		// the base schedule did not get them
		assertTrue(Double.isNaN(base.getMinimalTransferTimes().get(d1.getId(),
				Id.create("8570514:train", TransitStopFacility.class))));
	}

	private SwissRailRaptor raptor(TransitSchedule schedule, Vehicles vehicles) {
		var data = SwissRailRaptorData.create(schedule, vehicles, RaptorUtils.createStaticConfig(matsimConfig), network,
				new OccupancyData());
		return new SwissRailRaptor(data, new DefaultRaptorParametersForPerson(matsimConfig),
				new LeastCostRaptorRouteSelector(),
				new DefaultRaptorStopFinder(new DefaultRaptorIntermodalAccessEgress(), Map.of()),
				new DefaultRaptorInVehicleCostCalculator(), new DefaultRaptorTransferCostCalculator());
	}

	private List<? extends PlanElement> route(SwissRailRaptor raptor, double fromX, double toX) {
		ActivityFacility from = FacilitiesUtils.createActivityFacilities().getFactory()
				.createActivityFacility(Id.create("from", ActivityFacility.class), new Coord(fromX, 15.0));
		ActivityFacility to = FacilitiesUtils.createActivityFacilities().getFactory()
				.createActivityFacility(Id.create("to", ActivityFacility.class), new Coord(toX, 15.0));
		return raptor.calcRoute(DefaultRoutingRequest.of(from, to, 8 * 3600.0,
				PopulationUtils.getFactory().createPerson(Id.createPersonId("p")), new AttributesImpl()));
	}

	@Test
	public void raptorFindsARouteBetweenTwoFormerStopsThroughASyntheticLine() {
		Result result = build(List.of(), Map.of());

		// 1 km from next to the station stop (x = 100) to next to the last stop (x = 1100): too far to walk, and only
		// a synthetic line serves these stops
		List<? extends PlanElement> elements = route(raptor(result.routingSchedule, result.vehicles), 120.0, 1110.0);
		assertNotNull(elements);

		TransitPassengerRoute used = null;
		for (PlanElement element : elements) {
			if (element instanceof Leg leg && leg.getRoute() instanceof TransitPassengerRoute r) {
				used = r;
			}
		}
		assertNotNull("expected a pt leg", used);
		assertTrue("route " + used.getRouteId(), SyntheticScheduleBuilder.SyntheticIds.isSynthetic(used.getRouteId()));
		// it boards at one of the two stops next to the origin and gets off at one of the two next to the destination
		assertTrue(used.getAccessStopId().toString(), List.of(d0.getId(), d1.getId()).contains(used.getAccessStopId()));
		assertTrue(used.getEgressStopId().toString(), List.of(d2.getId(), d3.getId()).contains(used.getEgressStopId()));
	}

	@Test
	public void withoutTheSyntheticLinesThereIsNoPtBetweenThoseStops() {
		// the routing of the mobsim schedule: nothing serves Joli-Val and route du Lac any more
		List<? extends PlanElement> elements = route(raptor(base, baseVehicles), 120.0, 1110.0);
		if (elements != null) {
			for (PlanElement element : elements) {
				if (element instanceof Leg leg && leg.getRoute() instanceof TransitPassengerRoute r) {
					assertFalse(SyntheticScheduleBuilder.SyntheticIds.isSynthetic(r.getRouteId()));
				}
			}
		}
	}
}
