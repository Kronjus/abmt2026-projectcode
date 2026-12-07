package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.router.DefaultMainLegRouter.RouteCreator;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteFactories;
import org.matsim.core.router.RoutingModeMainModeIdentifier;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/** Step 3 acceptance tests: the leg on a synthetic route becomes a drt leg and the trip stays a pt trip. */
public class TestDrtLegRewriter {
	private final TransitScheduleFactory factory = new TransitScheduleFactoryImpl();
	private Network network;
	private TransitStopFacility d0, d1, d2;
	private TransitStopFacility trainA, trainB;
	private Map<Id<TransitStopFacility>, TransitStopFacility> stops;
	private RouteCreator creator;

	private TransitStopFacility stop(String id, double x, String link) {
		TransitStopFacility f = factory.createTransitStopFacility(Id.create(id, TransitStopFacility.class), new Coord(x, 0),
				false);
		f.setLinkId(Id.createLinkId(link));
		return f;
	}

	@Before
	public void setUp() {
		network = NetworkUtils.createNetwork();
		var n0 = NetworkUtils.createAndAddNode(network, Id.createNodeId("n0"), new Coord(0, 0));
		var n1 = NetworkUtils.createAndAddNode(network, Id.createNodeId("n1"), new Coord(1000, 0));
		var n2 = NetworkUtils.createAndAddNode(network, Id.createNodeId("n2"), new Coord(2000, 0));
		var n3 = NetworkUtils.createAndAddNode(network, Id.createNodeId("n3"), new Coord(3000, 0));
		for (var link : List.of( //
				NetworkUtils.createAndAddLink(network, Id.createLinkId("l0"), n0, n1, 1000.0, 10.0, 1000.0, 1.0),
				NetworkUtils.createAndAddLink(network, Id.createLinkId("l1"), n1, n2, 1000.0, 10.0, 1000.0, 1.0),
				NetworkUtils.createAndAddLink(network, Id.createLinkId("l2"), n2, n3, 1000.0, 10.0, 1000.0, 1.0))) {
			link.setAllowedModes(Set.of("car"));
		}

		d0 = stop("8570514:drt0.link:l0", 500, "l0");
		d1 = stop("8583517:drt1.link:l1", 1500, "l1");
		d2 = stop("8583520:drt2.link:l2", 2500, "l2");
		trainA = stop("8570514:train", 100, "l0");
		trainB = stop("8500000:far", 2900, "l2");
		stops = Map.of(d0.getId(), d0, d1.getId(), d1, d2.getId(), d2);

		// a stand-in for the DRT mode's route creator: a DrtRoute with a direct ride time and no distance
		creator = (departureTime, from, to, person, attributes, factories) -> {
			DrtRoute route = new DrtRoute(from.getId(), to.getId());
			route.setDirectRideTime(Math.abs(to.getCoord().getX() - from.getCoord().getX()) / 10.0);
			return route;
		};
	}

	private TransitLine line(String lineId, String routeId, TransitStopFacility from, TransitStopFacility to) {
		TransitLine line = factory.createTransitLine(Id.create(lineId, TransitLine.class));
		TransitRoute route = factory.createTransitRoute(Id.create(routeId, TransitRoute.class), null,
				List.of(factory.createTransitRouteStop(from, 0, 0), factory.createTransitRouteStop(to, 300, 300)), "bus");
		line.addRoute(route);
		return line;
	}

	private Leg ptLeg(String lineId, String routeId, TransitStopFacility from, TransitStopFacility to, double dep) {
		TransitLine line = line(lineId, routeId, from, to);
		DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(from, line,
				line.getRoutes().values().iterator().next(), to);
		route.setDistance(0.0);
		Leg leg = PopulationUtils.createLeg("pt");
		leg.setRoute(route);
		leg.setDepartureTime(dep);
		leg.setTravelTime(600.0);
		return leg;
	}

	private Leg synthetic(TransitStopFacility from, TransitStopFacility to, double dep) {
		return ptLeg("drtsyn_" + from.getId() + "_" + to.getId(), "drtsyn_" + from.getId() + "_" + to.getId(), from, to,
				dep);
	}

	private Activity interaction() {
		Activity activity = PopulationUtils.createActivityFromCoord("pt interaction", new Coord(0, 0));
		activity.setMaximumDuration(0.0);
		return activity;
	}

	private Leg walk(String mode) {
		Leg leg = PopulationUtils.createLeg(mode);
		leg.setTravelTime(100.0);
		return leg;
	}

	private DrtLegRewriter rewriter(List<PlanElement> routed) {
		RoutingModule delegate = request -> routed;
		return new DrtLegRewriter(delegate, stops, network, creator, new RouteFactories(),
				(from, to) -> 1234.0);
	}

	private org.matsim.core.router.RoutingRequest request() {
		var facilities = org.matsim.facilities.FacilitiesUtils.createActivityFacilities().getFactory();
		return org.matsim.core.router.DefaultRoutingRequest.of(
				facilities.createActivityFacility(Id.create("from", org.matsim.facilities.ActivityFacility.class),
						new Coord(0, 0)),
				facilities.createActivityFacility(Id.create("to", org.matsim.facilities.ActivityFacility.class),
						new Coord(3000, 0)),
				8 * 3600.0, PopulationUtils.getFactory().createPerson(Id.createPersonId("p")),
				new org.matsim.utils.objectattributes.attributable.AttributesImpl());
	}

	private static void setRoutingMode(List<? extends PlanElement> elements, String mode) {
		// what the trip router does with every leg of the result of a routing module
		for (PlanElement element : elements) {
			if (element instanceof Leg leg) {
				TripStructureUtils.setRoutingMode(leg, mode);
			}
		}
	}

	@Test
	public void aLegOnASyntheticRouteBecomesADrtLegWithADrtRoute() {
		Leg access = walk("walk");
		Leg egress = walk("walk");
		Leg syn = synthetic(d0, d1, 8 * 3600.0);
		Activity first = interaction();
		Activity second = interaction();

		List<? extends PlanElement> out = rewriter(List.of(access, first, syn, second, egress)).calcRoute(request());

		assertEquals(5, out.size());
		// walk legs and interaction activities are untouched
		assertSame(access, out.get(0));
		assertSame(first, out.get(1));
		assertSame(second, out.get(3));
		assertSame(egress, out.get(4));

		Leg drt = (Leg) out.get(2);
		assertNotSame(syn, drt);
		assertEquals("drt", drt.getMode());
		DrtRoute route = (DrtRoute) drt.getRoute();
		assertEquals(Id.createLinkId("l0"), route.getStartLinkId());
		assertEquals(Id.createLinkId("l1"), route.getEndLinkId());
		assertEquals(100.0, route.getDirectRideTime(), 1e-9);
		// the creator set no distance, so the free-flow distance of the pair is used (fares need it)
		assertEquals(1234.0, route.getDistance(), 1e-9);
		assertEquals(8 * 3600.0, drt.getDepartureTime().seconds(), 1e-9);
		assertEquals(600.0, drt.getTravelTime().seconds(), 1e-9);

		// the leg knows its stops: fares and the utility treat it as a PT leg between them
		assertTrue(DrtLegs.isDrtPtLeg(drt));
		assertEquals(d0.getId(), DrtLegs.accessStop(drt));
		assertEquals(d1.getId(), DrtLegs.egressStop(drt));
	}

	@Test
	public void aDrtOnlyTripKeepsTheRoutingModePtAndIsAPtTripForTheMainModeIdentifier() {
		// risk R4: a trip made only of drt legs must not be identified as a drt trip
		List<? extends PlanElement> out = rewriter(List.of(walk("walk"), interaction(), synthetic(d0, d2, 8 * 3600.0),
				interaction(), walk("walk"))).calcRoute(request());
		setRoutingMode(out, "pt");

		for (PlanElement element : out) {
			if (element instanceof Leg leg) {
				assertEquals("pt", TripStructureUtils.getRoutingMode(leg));
			}
		}
		assertEquals("pt", new RoutingModeMainModeIdentifier().identifyMainMode(out));
		assertEquals("drt", ((Leg) out.get(2)).getMode());
	}

	/** A real trip router with the rewriter as its routing module for pt, as in the simulation. */
	private List<? extends PlanElement> routeWithTripRouter(List<PlanElement> routed) {
		var router = new org.matsim.core.router.TripRouter.Builder(org.matsim.core.config.ConfigUtils.createConfig())
				.setRoutingModule("pt", rewriter(routed)).build();
		var facilities = org.matsim.facilities.FacilitiesUtils.createActivityFacilities().getFactory();
		return router.calcRoute("pt",
				facilities.createActivityFacility(Id.create("from", org.matsim.facilities.ActivityFacility.class),
						new Coord(0, 0)),
				facilities.createActivityFacility(Id.create("to", org.matsim.facilities.ActivityFacility.class),
						new Coord(3000, 0)),
				8 * 3600.0, PopulationUtils.getFactory().createPerson(Id.createPersonId("p")),
				new org.matsim.utils.objectattributes.attributable.AttributesImpl());
	}

	private void assertEveryLegIsPt(List<? extends PlanElement> trip) {
		int legs = 0;
		for (PlanElement element : trip) {
			if (element instanceof Leg leg) {
				legs++;
				assertEquals("leg " + leg.getMode() + " must carry the routing mode pt", "pt",
						TripStructureUtils.getRoutingMode(leg));
			}
		}
		assertTrue(legs > 0);
		assertEquals("pt", new RoutingModeMainModeIdentifier().identifyMainMode(trip));
	}

	@Test
	public void theTripRouterGivesEveryLegOfATripWithADrtLegTheRoutingModePt() {
		// walk, drt, train, walk: the rewritten drt leg, the real train leg and the walk legs all carry pt
		List<? extends PlanElement> mixed = routeWithTripRouter(List.of(walk("walk"), interaction(),
				synthetic(d0, d1, 8 * 3600.0), interaction(), ptLeg("train", "train_r", trainA, trainB, 8 * 3600.0 + 900.0),
				interaction(), walk("walk")));
		assertTrue(mixed.stream().anyMatch(e -> e instanceof Leg l && l.getMode().equals("drt")));
		assertEveryLegIsPt(mixed);
	}

	@Test
	public void theTripRouterGivesADrtOnlyTripTheRoutingModePt() {
		List<? extends PlanElement> drtOnly = routeWithTripRouter(
				List.of(walk("walk"), interaction(), synthetic(d0, d2, 8 * 3600.0), interaction(), walk("walk")));
		assertEquals(1, drtOnly.stream().filter(e -> e instanceof Leg l && l.getMode().equals("drt")).count());
		assertEveryLegIsPt(drtOnly);
	}

	@Test
	public void theTripRouterKeepsTheRoutingModeAlsoForTwoDrtLegs() {
		assertEveryLegIsPt(routeWithTripRouter(List.of(walk("walk"), interaction(), synthetic(d0, d1, 8 * 3600.0),
				interaction(), synthetic(d1, d2, 9 * 3600.0), interaction(), walk("walk"))));
	}

	@Test
	public void realPtLegsAreLeftAlone() {
		Leg train = ptLeg("train", "train_r", trainA, trainB, 9 * 3600.0);
		List<? extends PlanElement> out = rewriter(List.of(walk("walk"), interaction(), train, interaction(), walk("walk")))
				.calcRoute(request());
		assertSame(train, out.get(2));
		assertEquals("pt", ((Leg) out.get(2)).getMode());
	}

	@Test
	public void aTripWithDrtAndATrainKeepsBothInOrder() {
		Leg drt = synthetic(d0, d1, 8 * 3600.0);
		Leg train = ptLeg("train", "train_r", trainA, trainB, 8 * 3600.0 + 900.0);
		DrtLegRewriter rewriter = rewriter(List.of(walk("walk"), interaction(), drt, interaction(), train, interaction(),
				walk("walk")));
		List<? extends PlanElement> out = rewriter.calcRoute(request());

		assertEquals("drt", ((Leg) out.get(2)).getMode());
		assertSame(train, out.get(4));
		assertEquals(1, rewriter.rewrittenLegs());
		assertEquals(1, rewriter.tripsWithDrt());
		assertEquals(0, rewriter.chainedLegs());

		setRoutingMode(out, "pt");
		assertEquals("pt", new RoutingModeMainModeIdentifier().identifyMainMode(out));
	}

	@Test
	public void consecutiveSyntheticLegsAreRewrittenAndCounted() {
		// A to B then B to C, although the direct pair A to C exists: counted as a diagnostic
		DrtLegRewriter rewriter = rewriter(List.of(walk("walk"), interaction(), synthetic(d0, d1, 8 * 3600.0), interaction(),
				synthetic(d1, d2, 8 * 3600.0 + 900.0), interaction(), walk("walk")));
		List<? extends PlanElement> out = rewriter.calcRoute(request());

		assertEquals("drt", ((Leg) out.get(2)).getMode());
		assertEquals("drt", ((Leg) out.get(4)).getMode());
		assertEquals(2, rewriter.rewrittenLegs());
		assertEquals(1, rewriter.chainedLegs());
	}

	@Test
	public void aRealVehicleLegBetweenTwoDrtLegsIsNotACountedChain() {
		DrtLegRewriter rewriter = rewriter(List.of(walk("walk"), interaction(), synthetic(d0, d1, 8 * 3600.0), interaction(),
				ptLeg("train", "train_r", trainA, trainB, 8 * 3600.0 + 900.0), interaction(),
				synthetic(d1, d2, 9 * 3600.0), interaction(), walk("walk")));
		rewriter.calcRoute(request());
		assertEquals(2, rewriter.rewrittenLegs());
		assertEquals(0, rewriter.chainedLegs());
	}

	@Test
	public void noRouteStaysNoRoute() {
		RoutingModule none = request -> null;
		DrtLegRewriter rewriter = new DrtLegRewriter(none, stops, network, creator, new RouteFactories(), (a, b) -> 0.0);
		assertNull(rewriter.calcRoute(request()));
	}

	@Test(expected = IllegalStateException.class)
	public void aSyntheticRouteWithAnUnknownStopIsAnError() {
		TransitStopFacility unknown = stop("9999:unknown", 0, "l0");
		rewriter(List.of(walk("walk"), interaction(), synthetic(unknown, d1, 8 * 3600.0), interaction(), walk("walk")))
				.calcRoute(request());
	}
}
