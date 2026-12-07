package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.dvrp.router.DefaultMainLegRouter.RouteCreator;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteFactories;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * Wraps the routing module bound for {@code pt} (spec 4.2). After SwissRailRaptor has routed over the synthetic lines,
 * every leg on a synthetic route ({@code drtsyn_} prefix) is replaced by a real {@code drt} leg that carries a
 * {@code DrtRoute} between the links of the boarding and alighting stop. The access and egress walk legs and the
 * {@code pt interaction} activities stay as they are, so the trip keeps its structure and, because the trip router sets
 * the routing mode {@code pt} on every leg of the result, it is still a {@code pt} trip (also if it consists of
 * {@code drt} legs only).
 *
 * <p>The mobsim never sees a synthetic line: it only gets the {@code drt} legs. The boarding and alighting stop are
 * stored on the leg ({@link DrtLegs}) because fares and the utility treat the leg as a PT leg between those stops.
 */
public final class DrtLegRewriter implements RoutingModule {
	private static final Logger LOG = LogManager.getLogger(DrtLegRewriter.class);

	private final RoutingModule delegate;
	private final Map<Id<TransitStopFacility>, TransitStopFacility> drtStops;
	private final Network network;
	private final RouteCreator routeCreator;
	private final RouteFactories routeFactories;
	/** Free-flow distance in metres between two links, used when the route creator sets no distance. */
	private final BiFunction<Id<Link>, Id<Link>, Double> distance;

	private final AtomicLong rewritten = new AtomicLong();
	private final AtomicLong tripsWithDrt = new AtomicLong();
	private final AtomicLong chained = new AtomicLong();

	public DrtLegRewriter(RoutingModule delegate, Map<Id<TransitStopFacility>, TransitStopFacility> drtStops,
			Network network, RouteCreator routeCreator, RouteFactories routeFactories,
			BiFunction<Id<Link>, Id<Link>, Double> distance) {
		this.delegate = delegate;
		this.drtStops = drtStops;
		this.network = network;
		this.routeCreator = routeCreator;
		this.routeFactories = routeFactories;
		this.distance = distance;
	}

	@Override
	public List<? extends PlanElement> calcRoute(RoutingRequest request) {
		List<? extends PlanElement> elements = delegate.calcRoute(request);
		if (elements == null) {
			return null;
		}

		List<PlanElement> result = new ArrayList<>(elements.size());
		boolean previousLegWasDrt = false;
		boolean any = false;

		for (PlanElement element : elements) {
			if (element instanceof Leg leg && leg.getRoute() instanceof TransitPassengerRoute route
					&& SyntheticScheduleBuilder.SyntheticIds.isSynthetic(route.getRouteId())) {
				if (previousLegWasDrt) {
					// A to B then B to C: the direct pair A to C always exists, so RAPTOR should not need this
					chained.incrementAndGet();
				}
				result.add(rewrite(leg, route, request));
				previousLegWasDrt = true;
				any = true;
				rewritten.incrementAndGet();
			} else {
				result.add(element);
				if (element instanceof Leg leg && !"walk".equals(leg.getMode()) && !"transit_walk".equals(leg.getMode())
						&& !"non_network_walk".equals(leg.getMode())) {
					previousLegWasDrt = false; // a real vehicle leg between two drt legs
				}
			}
		}
		if (any) {
			tripsWithDrt.incrementAndGet();
		}
		return result;
	}

	private Leg rewrite(Leg original, TransitPassengerRoute route, RoutingRequest request) {
		TransitStopFacility access = drtStops.get(route.getAccessStopId());
		TransitStopFacility egress = drtStops.get(route.getEgressStopId());
		if (access == null || egress == null) {
			throw new IllegalStateException("Synthetic route " + route.getRouteId() + " refers to unknown DRT stops "
					+ route.getAccessStopId() + " / " + route.getEgressStopId());
		}

		Link from = network.getLinks().get(access.getLinkId());
		Link to = network.getLinks().get(egress.getLinkId());
		Route drtRoute = routeCreator.createRoute(original.getDepartureTime().seconds(), from, to, request.getPerson(),
				request.getAttributes(), routeFactories);

		double length = drtRoute.getDistance();
		if (Double.isNaN(length) || length <= 0.0) {
			// distance-based fares use the route distance of the replaced PT leg
			drtRoute.setDistance(distance.apply(access.getLinkId(), egress.getLinkId()));
		}

		Leg leg = PopulationUtils.createLeg(DrtPtConfigGroup.DRT_MODE);
		leg.setRoute(drtRoute);
		leg.setDepartureTime(original.getDepartureTime().seconds());
		if (original.getTravelTime().isDefined()) {
			leg.setTravelTime(original.getTravelTime().seconds());
		}
		// keeps the routing mode and any other attribute of the replaced leg
		original.getAttributes().getAsMap().forEach((key, value) -> leg.getAttributes().putAttribute(key, value));
		DrtLegs.setStops(leg, access.getId(), egress.getId());
		return leg;
	}

	public long rewrittenLegs() {
		return rewritten.get();
	}

	public long tripsWithDrt() {
		return tripsWithDrt.get();
	}

	/** Trips with two consecutive synthetic legs. Should be zero, because the direct pair always exists. */
	public long chainedLegs() {
		return chained.get();
	}

	public void logDiagnostics() {
		LOG.info("DRT leg rewrite: {} legs on synthetic routes rewritten in {} trips, {} consecutive synthetic legs",
				rewritten.get(), tripsWithDrt.get(), chained.get());
	}
}
