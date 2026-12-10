package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.costcalculators.FreespeedTravelTimeAndDisutility;

/**
 * Free-flow car time and distance between two links of the road network, the basis of the expected DRT ride time
 * and of the distance of a DRT leg (distance-based fares use it). Results are cached per link pair.
 */
public class FreeFlowTimes {
	/** Time in seconds and length in metres of the free-flow shortest path. */
	public record PathInfo(double time_s, double distance_m) {
	}

	private final Network network;
	private final LeastCostPathCalculator calculator;
	private final ConcurrentMap<String, PathInfo> cache = new ConcurrentHashMap<>();

	public FreeFlowTimes(Network fullNetwork) {
		Network car = NetworkUtils.createNetwork();
		new TransportModeNetworkFilter(fullNetwork).filter(car, Set.of("car"));
		this.network = car;

		// free-flow time as the cost, no distance or money terms: the cost per second is performing - traveling, so
		// traveling = -1 (all zeros would make every path free and the result arbitrary)
		FreespeedTravelTimeAndDisutility freeFlow = new FreespeedTravelTimeAndDisutility(-1.0, 0.0, 0.0);
		this.calculator = new SpeedyALTFactory().createPathCalculator(car, freeFlow, freeFlow);
	}

	/** Free-flow time and distance from the end of {@code from} to the end of {@code to}, plus the target link. */
	public synchronized PathInfo between(Id<Link> from, Id<Link> to) {
		String key = from + ">" + to;
		PathInfo cached = cache.get(key);
		if (cached != null) {
			return cached;
		}
		Link fromLink = network.getLinks().get(from);
		Link toLink = network.getLinks().get(to);
		if (fromLink == null || toLink == null) {
			throw new IllegalArgumentException("Link " + (fromLink == null ? from : to) + " is not a car link");
		}

		LeastCostPathCalculator.Path path = calculator.calcLeastCostPath(fromLink.getToNode(), toLink.getFromNode(), 0.0,
				null, null);
		if (path == null) {
			throw new IllegalStateException("No car path from link " + from + " to link " + to);
		}

		double time = path.travelTime + toLink.getLength() / toLink.getFreespeed();
		double distance = toLink.getLength();
		for (Link link : path.links) {
			distance += link.getLength();
		}
		PathInfo info = new PathInfo(time, distance);
		cache.put(key, info);
		return info;
	}
}
