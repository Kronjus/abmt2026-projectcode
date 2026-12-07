package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.utils.geometry.CoordUtils;

/**
 * Generates the DRT stops the way the Uvrier SmartShuttle pilot did: virtual stops about 150 m
 * apart on slow roads, spread so that every resident has a stop near their home, plus strategic
 * anchors (the former bus stops, the schools). Pure logic, no file access.
 *
 * <p>Order of the work:
 * <ol>
 * <li>anchors (former stops of the removed lines, then school sites) are moved to a suitable link;</li>
 * <li>infill stops are added on eligible links near homes until the nearest stop is closer than
 * {@code stopSpacing} everywhere (farthest-point rule, never closer than {@code minInfillDistance});</li>
 * <li>homes that still have no stop within {@code coverageRadius} get one by greedy set cover.</li>
 * </ol>
 *
 * <p>Rules: at most one stop per link (the pseudo-schedule builder maps request links to stops); every
 * stop lies on a link of the strongly connected component of the depot, so vehicles can reach it;
 * infill only on car links with freespeed up to {@code maxStopSpeedKmh}, and only inside the town
 * radius or a village core. Groups (town or corridor) are assigned by location.
 */
public class DrtStopGenerator {
	public static final String KIND_FORMER = "former";
	public static final String KIND_EDUCATION = "education";
	public static final String KIND_INFILL = "infill";
	public static final String KIND_DESTINATION = "destination";

	/** An existing place that must get a stop. */
	public record Anchor(String name, String uic, Coord coord, Id<Link> preferredLink, List<String> formerIds,
			String kind) {
	}

	public record Home(String id, Coord coord, Id<Link> link) {
	}

	/** A location of a non-home activity (education, shop, leisure, work, other) and its visits by the 10% sample. */
	public record Destination(String id, String type, Coord coord, int visits) {
	}

	/** A cluster of uncovered destinations that no eligible link could serve. */
	public record UnservedCluster(Coord centre, int locations, int visits, String types, String reason) {
	}

	/** Coverage of the destinations of one type in one zone. */
	public record DestinationCoverage(String type, String group, int locations, int coveredLocations, int visits,
			int coveredVisits) {
	}

	/** {@code needsMarking}: the stop is on a link faster than maxStopSpeedKmh and needs a sign there. */
	public record Stop(String id, String name, Coord coord, Id<Link> link, String kind, String group,
			List<String> formerIds, boolean needsMarking) {
	}

	/** Coverage of the homes of one group. */
	public static class Coverage {
		public int homes;
		public int covered;
		public int coveredByWalking;
		public double meanBeeline;
		public double maxBeeline;
		public double meanWalking;
		public double maxWalking;

		public double share() {
			return homes == 0 ? 1.0 : (double) covered / homes;
		}

		public double walkingShare() {
			return homes == 0 ? 1.0 : (double) coveredByWalking / homes;
		}
	}

	public record UncoveredArea(Coord centre, int homes, double nearestStop) {
	}

	public static class Result {
		public final List<Stop> stops = new ArrayList<>();
		public final Map<String, String> formerToStop = new LinkedHashMap<>();
		public final List<String> notes = new ArrayList<>();
		public final List<Link> eligibleLinks = new ArrayList<>();
		public int eligibleLinksNotConnected;
		public int candidateLinks;
		public int anchorsRequested;
		public int anchorsPlaced;
		public int educationRequested;
		public int educationPlaced;
		public final Map<String, Coverage> coverage = new LinkedHashMap<>();
		public final List<UncoveredArea> uncoveredAreas = new ArrayList<>();
		/** Per home: beeline distance to the nearest stop and estimated walking distance (metres). */
		public double[] homeBeeline;
		public double[] homeWalking;
		public String[] homeGroup;
		public double[] infillNearestNeighbour;
		public double[] allNearestNeighbour;
		public List<Destination> destinations = List.of();
		/** Per destination: beeline distance to the nearest stop. */
		public double[] destinationDistance = new double[0];
		public final List<DestinationCoverage> destinationCoverage = new ArrayList<>();
		public int destinationStops;
		public int destinationClustersUnplaced;
		public final List<UnservedCluster> unservedClusters = new ArrayList<>();
	}

	private record Centre(Coord coord, boolean town, double radius) {
	}

	private record Zone(String group, boolean inside) {
	}

	private final DrtPtConfigGroup config;
	private final List<Centre> centres = new ArrayList<>();

	public DrtStopGenerator(DrtPtConfigGroup config) {
		this.config = config;

		List<Coord> town = DrtPtConfigGroup.parseCoords(config.townCentres);
		for (int i = 0; i < town.size(); i++) {
			centres.add(new Centre(town.get(i), true, i == 0 ? config.townRadius : config.villageCoreRadius));
		}
		for (Coord coord : DrtPtConfigGroup.parseCoords(config.corridorCentres)) {
			centres.add(new Centre(coord, false, config.villageCoreRadius));
		}
		if (centres.isEmpty()) {
			throw new IllegalArgumentException("At least one town or corridor centre is needed");
		}
	}

	/** Group by location: the nearest centre whose radius contains the point, else the nearest centre. */
	private Zone zoneOf(Coord point) {
		Centre inside = null;
		double insideDistance = Double.POSITIVE_INFINITY;
		Centre nearest = null;
		double nearestDistance = Double.POSITIVE_INFINITY;
		for (Centre centre : centres) {
			double distance = CoordUtils.calcEuclideanDistance(point, centre.coord());
			if (distance < nearestDistance) {
				nearest = centre;
				nearestDistance = distance;
			}
			if (distance <= centre.radius() && distance < insideDistance) {
				inside = centre;
				insideDistance = distance;
			}
		}
		Centre chosen = inside != null ? inside : nearest;
		return new Zone(chosen.town() ? DrtStopGroups.TOWN : DrtStopGroups.CORRIDOR, inside != null);
	}

	/** True inside the town radius or a village core. */
	public boolean inCatchment(Coord point) {
		return zoneOf(point).inside();
	}

	/** Group (town or corridor) of a location. */
	public String groupOf(Coord point) {
		return zoneOf(point).group();
	}

	/** Nodes of the strongly connected component of the depot link, on car links only. */
	public static Set<Id<Node>> connectedNodes(Network network, Id<Link> depotLink) {
		Link depot = network.getLinks().get(depotLink);
		if (depot == null || !depot.getAllowedModes().contains("car")) {
			throw new IllegalArgumentException("Depot link " + depotLink + " is not a car link of the network");
		}
		Set<Id<Node>> forward = reach(network, depot.getToNode(), true);
		Set<Id<Node>> backward = reach(network, depot.getToNode(), false);
		forward.retainAll(backward);
		return forward;
	}

	private static Set<Id<Node>> reach(Network network, Node start, boolean forward) {
		Set<Id<Node>> seen = new HashSet<>();
		Deque<Node> queue = new ArrayDeque<>();
		seen.add(start.getId());
		queue.add(start);
		while (!queue.isEmpty()) {
			Node node = queue.poll();
			for (Link link : forward ? node.getOutLinks().values() : node.getInLinks().values()) {
				if (!link.getAllowedModes().contains("car")) {
					continue;
				}
				Node next = forward ? link.getToNode() : link.getFromNode();
				if (seen.add(next.getId())) {
					queue.add(next);
				}
			}
		}
		return seen;
	}

	static Coord midpoint(Link link) {
		return new Coord((link.getFromNode().getCoord().getX() + link.getToNode().getCoord().getX()) / 2.0,
				(link.getFromNode().getCoord().getY() + link.getToNode().getCoord().getY()) / 2.0);
	}

	static double distanceToLink(Coord p, Link link) {
		Coord a = link.getFromNode().getCoord();
		Coord b = link.getToNode().getCoord();
		double dx = b.getX() - a.getX();
		double dy = b.getY() - a.getY();
		double lengthSquared = dx * dx + dy * dy;
		double t = lengthSquared == 0.0 ? 0.0
				: Math.max(0.0, Math.min(1.0, ((p.getX() - a.getX()) * dx + (p.getY() - a.getY()) * dy) / lengthSquared));
		return Math.hypot(p.getX() - (a.getX() + t * dx), p.getY() - (a.getY() + t * dy));
	}

	private static double distance(Coord a, Coord b) {
		return CoordUtils.calcEuclideanDistance(a, b);
	}

	private static class Candidate {
		final Link link;
		final Coord coord;
		double nearestStop = Double.POSITIVE_INFINITY;

		Candidate(Link link) {
			this.link = link;
			this.coord = midpoint(link);
		}
	}

	public Result generate(Network network, Id<Link> depotLink, List<Anchor> anchors, List<Anchor> schools,
			List<Home> homes) {
		return generate(network, depotLink, anchors, schools, homes, List.of());
	}

	public Result generate(Network network, Id<Link> depotLink, List<Anchor> anchors, List<Anchor> schools,
			List<Home> homes, List<Destination> destinations) {
		Result result = new Result();
		Set<Id<Node>> connected = connectedNodes(network, depotLink);
		double maxSpeed = config.maxStopSpeedKmh / 3.6 + 1e-6;

		// --- eligible links (for the map and the candidates)
		List<Candidate> candidates = new ArrayList<>();
		for (Link link : network.getLinks().values()) {
			if (!link.getAllowedModes().contains("car") || link.getFreespeed() > maxSpeed
					|| link.getLength() < config.minStopLinkLength) {
				continue;
			}
			if (!zoneOf(midpoint(link)).inside()) {
				continue;
			}
			if (!connected.contains(link.getFromNode().getId()) || !connected.contains(link.getToNode().getId())) {
				result.eligibleLinksNotConnected++;
				continue;
			}
			result.eligibleLinks.add(link);
			// only links within reach of a home can carry infill that helps a resident
			Coord mid = midpoint(link);
			boolean nearHome = false;
			for (Home home : homes) {
				if (distance(mid, home.coord()) <= config.coverageRadius) {
					nearHome = true;
					break;
				}
			}
			if (nearHome) {
				candidates.add(new Candidate(link));
			}
		}
		result.candidateLinks = candidates.size();
		candidates.sort(Comparator.comparing(c -> c.link.getId().toString()));

		Set<Id<Link>> usedLinks = new HashSet<>();
		double[] homeDistance = new double[homes.size()];
		Arrays.fill(homeDistance, Double.POSITIVE_INFINITY);
		int[] sequence = { 0 };

		// --- 1. anchors: former stops first, then school sites
		List<Stop> placed = new ArrayList<>();
		result.anchorsRequested = anchors.size();
		result.educationRequested = schools.size();

		for (Anchor anchor : anchors) {
			Stop stop = place(network, connected, anchor, usedLinks, placed, sequence, null, result);
			if (stop != null) {
				result.anchorsPlaced++;
				register(stop, placed, candidates, homes, homeDistance, usedLinks);
			}
		}
		for (Anchor school : schools) {
			// a school next to an existing stop needs no stop of its own
			if (nearestStopDistance(school.coord(), placed) < config.minInfillDistance) {
				result.notes.add("School site '" + school.name() + "' is within " + config.minInfillDistance
						+ " m of an existing stop, no extra stop");
				result.educationRequested--;
				continue;
			}
			Stop stop = place(network, connected, school, usedLinks, placed, sequence, anchors, result);
			if (stop != null) {
				result.educationPlaced++;
				register(stop, placed, candidates, homes, homeDistance, usedLinks);
			}
		}

		// --- 2. infill by the farthest-point rule
		int hardLimit = Math.max(500, 5 * config.maxStops);
		while (placed.size() < hardLimit) {
			Candidate best = null;
			for (Candidate candidate : candidates) {
				if (usedLinks.contains(candidate.link.getId()) || candidate.nearestStop < config.minInfillDistance) {
					continue;
				}
				if (best == null || candidate.nearestStop > best.nearestStop) {
					best = candidate;
				}
			}
			if (best == null || best.nearestStop < config.stopSpacing) {
				break;
			}
			addInfill(best, anchors, placed, candidates, homes, homeDistance, usedLinks, sequence);
		}

		// --- 3. coverage repair by greedy set cover
		while (placed.size() < hardLimit) {
			Candidate best = null;
			int bestCount = 0;
			for (Candidate candidate : candidates) {
				if (usedLinks.contains(candidate.link.getId()) || candidate.nearestStop < config.minInfillDistance) {
					continue;
				}
				int count = 0;
				for (int i = 0; i < homes.size(); i++) {
					if (homeDistance[i] > config.coverageRadius
							&& distance(candidate.coord, homes.get(i).coord()) <= config.coverageRadius) {
						count++;
					}
				}
				if (count > bestCount) {
					best = candidate;
					bestCount = count;
				}
			}
			if (best == null) {
				break;
			}
			addInfill(best, anchors, placed, candidates, homes, homeDistance, usedLinks, sequence);
		}

		// --- 4. repair pass in town for clusters that only faster roads can serve
		repairTownClusters(network, connected, homes, anchors, placed, homeDistance, usedLinks, sequence, hardLimit);

		// --- 5. stops for clusters of destinations (work, shop, leisure, ...) that no stop reaches
		addDestinationStops(network, connected, destinations, anchors, placed, candidates, homes, homeDistance, usedLinks,
				sequence, hardLimit, result);

		result.stops.addAll(placed);
		result.destinations = destinations;
		measure(network, connected, homes, result);
		return result;
	}

	private List<Candidate> eligiblePool(Network network, Set<Id<Node>> connected, double maxSpeed, boolean townOnly,
			List<Stop> placed) {
		List<Candidate> pool = new ArrayList<>();
		for (Link link : network.getLinks().values()) {
			if (!link.getAllowedModes().contains("car") || link.getFreespeed() > maxSpeed
					|| link.getLength() < config.minStopLinkLength || !suitable(link, connected)) {
				continue;
			}
			Zone zone = zoneOf(midpoint(link));
			if (zone.inside() && (!townOnly || DrtStopGroups.TOWN.equals(zone.group()))) {
				pool.add(new Candidate(link));
			}
		}
		pool.sort(Comparator.comparing(c -> c.link.getId().toString()));
		for (Candidate candidate : pool) {
			for (Stop stop : placed) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
		}
		return pool;
	}

	/**
	 * Uncovered destinations are grouped (within {@code clusterRadius}); a cluster with at least
	 * {@code destinationMinLocations} locations or {@code destinationMinVisits} visits gets a stop on an eligible link,
	 * clusters with the most visits first. A cluster in town that only roads up to {@code repairMaxSpeedKmh} reach may
	 * use the repair rule, flagged needsMarking. The loop does not stop at {@code maxStops}: the caller needs the real
	 * number of stops, and decides.
	 */
	private void addDestinationStops(Network network, Set<Id<Node>> connected, List<Destination> destinations,
			List<Anchor> anchors, List<Stop> placed, List<Candidate> homeCandidates, List<Home> homes,
			double[] homeDistance, Set<Id<Link>> usedLinks, int[] sequence, int hardLimit, Result result) {
		if (destinations.isEmpty()) {
			return;
		}
		double normalSpeed = config.maxStopSpeedKmh / 3.6 + 1e-6;
		List<Candidate> slow = eligiblePool(network, connected, normalSpeed, false, placed);
		List<Candidate> fast = eligiblePool(network, connected, config.repairMaxSpeedKmh / 3.6 + 1e-6, true, placed);

		int n = destinations.size();
		double[] nearest = new double[n];
		boolean[] inside = new boolean[n];
		for (int i = 0; i < n; i++) {
			nearest[i] = nearestStopDistance(destinations.get(i).coord(), placed);
			inside[i] = zoneOf(destinations.get(i).coord()).inside();
		}

		Set<Integer> skipped = new HashSet<>();
		while (placed.size() < hardLimit) {
			List<Integer> uncovered = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				if (inside[i] && nearest[i] > config.coverageRadius && !skipped.contains(i)) {
					uncovered.add(i);
				}
			}
			uncovered.sort(Comparator.<Integer>comparingInt(i -> -destinations.get(i).visits()).thenComparingInt(i -> i));

			// the qualifying cluster with the most visits
			List<Integer> best = null;
			int bestVisits = -1;
			for (int seed : uncovered) {
				List<Integer> cluster = new ArrayList<>();
				int visits = 0;
				for (int other : uncovered) {
					if (distance(destinations.get(seed).coord(), destinations.get(other).coord()) <= config.clusterRadius) {
						cluster.add(other);
						visits += destinations.get(other).visits();
					}
				}
				boolean qualifies = cluster.size() >= config.destinationMinLocations
						|| visits >= config.destinationMinVisits;
				if (qualifies && visits > bestVisits) {
					best = cluster;
					bestVisits = visits;
				}
			}
			if (best == null) {
				break;
			}

			Candidate chosen = bestDestinationCandidate(slow, destinations, uncovered, best, usedLinks);
			if (chosen == null) {
				double cx = best.stream().mapToDouble(i -> destinations.get(i).coord().getX()).average().orElse(0.0);
				double cy = best.stream().mapToDouble(i -> destinations.get(i).coord().getY()).average().orElse(0.0);
				if (DrtStopGroups.TOWN.equals(zoneOf(new Coord(cx, cy)).group())) {
					chosen = bestDestinationCandidate(fast, destinations, uncovered, best, usedLinks);
				}
			}
			if (chosen == null) {
				skipped.addAll(best);
				result.destinationClustersUnplaced++;
				double ux = best.stream().mapToDouble(i -> destinations.get(i).coord().getX()).average().orElse(0.0);
				double uy = best.stream().mapToDouble(i -> destinations.get(i).coord().getY()).average().orElse(0.0);
				Coord centre = new Coord(ux, uy);
				boolean town = DrtStopGroups.TOWN.equals(zoneOf(centre).group());
				result.unservedClusters.add(new UnservedCluster(centre, best.size(),
						best.stream().mapToInt(i -> destinations.get(i).visits()).sum(),
						best.stream().map(i -> destinations.get(i).type()).distinct().sorted()
								.collect(java.util.stream.Collectors.joining("+")),
						town ? "no eligible link up to " + (int) config.repairMaxSpeedKmh + " km/h within reach (town)"
								: "no eligible link up to " + (int) config.maxStopSpeedKmh
										+ " km/h within reach, and the faster-road repair is for town only (corridor)"));
				continue;
			}

			String uic = nearestAnchor(chosen.coord, anchors).map(Anchor::uic).orElse("0");
			String group = zoneOf(chosen.coord).group();
			int number = sequence[0]++;
			Stop stop = new Stop(uic + ":drt" + number + ".link:" + chosen.link.getId(), "DRT destination " + number,
					chosen.coord, chosen.link.getId(), KIND_DESTINATION, group, List.of(),
					chosen.link.getFreespeed() > normalSpeed);
			placed.add(stop);
			usedLinks.add(stop.link());
			result.destinationStops++;
			for (Candidate candidate : slow) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
			for (Candidate candidate : fast) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
			for (Candidate candidate : homeCandidates) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
			for (int i = 0; i < homes.size(); i++) {
				homeDistance[i] = Math.min(homeDistance[i], distance(homes.get(i).coord(), stop.coord()));
			}
			for (int i = 0; i < n; i++) {
				nearest[i] = Math.min(nearest[i], distance(destinations.get(i).coord(), stop.coord()));
			}
		}
	}

	/**
	 * The free candidate that reaches the most visits of the uncovered destinations, among those that reach at least one
	 * location of the cluster being served (a stop for another, non-qualifying destination does not serve the cluster).
	 */
	private Candidate bestDestinationCandidate(List<Candidate> pool, List<Destination> destinations,
			List<Integer> uncovered, List<Integer> cluster, Set<Id<Link>> usedLinks) {
		Candidate best = null;
		int bestVisits = 0;
		for (Candidate candidate : pool) {
			if (usedLinks.contains(candidate.link.getId()) || candidate.nearestStop < config.minInfillDistance) {
				continue;
			}
			boolean servesCluster = false;
			for (int i : cluster) {
				if (distance(candidate.coord, destinations.get(i).coord()) <= config.coverageRadius) {
					servesCluster = true;
					break;
				}
			}
			if (!servesCluster) {
				continue;
			}
			int visits = 0;
			for (int i : uncovered) {
				if (distance(candidate.coord, destinations.get(i).coord()) <= config.coverageRadius) {
					visits += destinations.get(i).visits();
				}
			}
			if (visits > bestVisits) {
				best = candidate;
				bestVisits = visits;
			}
		}
		return best;
	}

	/**
	 * Uncovered homes in town, in clusters of at least {@code repairMinClusterHomes}, may get a stop on a link up to
	 * {@code repairMaxSpeedKmh}. Stops on a link faster than {@code maxStopSpeedKmh} are flagged needsMarking.
	 */
	private void repairTownClusters(Network network, Set<Id<Node>> connected, List<Home> homes, List<Anchor> anchors,
			List<Stop> placed, double[] homeDistance, Set<Id<Link>> usedLinks, int[] sequence, int hardLimit) {
		double repairSpeed = config.repairMaxSpeedKmh / 3.6 + 1e-6;
		double normalSpeed = config.maxStopSpeedKmh / 3.6 + 1e-6;

		List<Candidate> pool = new ArrayList<>();
		for (Link link : network.getLinks().values()) {
			if (!link.getAllowedModes().contains("car") || link.getFreespeed() > repairSpeed
					|| link.getLength() < config.minStopLinkLength || !suitable(link, connected)) {
				continue;
			}
			Zone zone = zoneOf(midpoint(link));
			if (zone.inside() && DrtStopGroups.TOWN.equals(zone.group())) {
				pool.add(new Candidate(link));
			}
		}
		pool.sort(Comparator.comparing(c -> c.link.getId().toString()));
		for (Candidate candidate : pool) {
			for (Stop stop : placed) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
		}

		boolean[] town = new boolean[homes.size()];
		for (int i = 0; i < homes.size(); i++) {
			Zone zone = zoneOf(homes.get(i).coord());
			town[i] = zone.inside() && DrtStopGroups.TOWN.equals(zone.group());
		}

		Set<Integer> unrepairable = new HashSet<>();
		while (placed.size() < hardLimit) {
			List<Integer> uncovered = new ArrayList<>();
			for (int i = 0; i < homes.size(); i++) {
				if (town[i] && homeDistance[i] > config.coverageRadius && !unrepairable.contains(i)) {
					uncovered.add(i);
				}
			}

			// the largest cluster of uncovered homes
			List<Integer> bestCluster = List.of();
			for (int seed : uncovered) {
				List<Integer> cluster = new ArrayList<>();
				for (int other : uncovered) {
					if (distance(homes.get(seed).coord(), homes.get(other).coord()) <= config.clusterRadius) {
						cluster.add(other);
					}
				}
				if (cluster.size() > bestCluster.size()) {
					bestCluster = cluster;
				}
			}
			if (bestCluster.size() < config.repairMinClusterHomes) {
				break;
			}

			Candidate best = null;
			int bestCount = 0;
			for (Candidate candidate : pool) {
				if (usedLinks.contains(candidate.link.getId()) || candidate.nearestStop < config.minInfillDistance) {
					continue;
				}
				int count = 0;
				for (int i : bestCluster) {
					if (distance(candidate.coord, homes.get(i).coord()) <= config.coverageRadius) {
						count++;
					}
				}
				if (count > bestCount) {
					best = candidate;
					bestCount = count;
				}
			}
			if (best == null) {
				unrepairable.addAll(bestCluster);
				continue;
			}

			String uic = nearestAnchor(best.coord, anchors).map(Anchor::uic).orElse("0");
			String group = zoneOf(best.coord).group();
			int number = sequence[0]++;
			boolean marking = best.link.getFreespeed() > normalSpeed;
			Stop stop = new Stop(uic + ":drt" + number + ".link:" + best.link.getId(), "DRT " + group + " " + number,
					best.coord, best.link.getId(), KIND_INFILL, group, List.of(), marking);
			placed.add(stop);
			usedLinks.add(stop.link());
			for (Candidate candidate : pool) {
				candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
			}
			for (int i = 0; i < homes.size(); i++) {
				homeDistance[i] = Math.min(homeDistance[i], distance(homes.get(i).coord(), stop.coord()));
			}
		}
	}

	private void addInfill(Candidate candidate, List<Anchor> anchors, List<Stop> placed, List<Candidate> candidates,
			List<Home> homes, double[] homeDistance, Set<Id<Link>> usedLinks, int[] sequence) {
		String uic = nearestAnchor(candidate.coord, anchors).map(Anchor::uic).orElse("0");
		String group = zoneOf(candidate.coord).group();
		int number = sequence[0]++;
		String id = uic + ":drt" + number + ".link:" + candidate.link.getId();
		Stop stop = new Stop(id, "DRT " + group + " " + number, candidate.coord, candidate.link.getId(),
				KIND_INFILL, group, List.of(), false);
		placed.add(stop);
		register(stop, placed, candidates, homes, homeDistance, usedLinks);
	}

	private static java.util.Optional<Anchor> nearestAnchor(Coord point, List<Anchor> anchors) {
		return anchors.stream().min(Comparator.comparingDouble(a -> distance(point, a.coord())));
	}

	private static double nearestStopDistance(Coord point, List<Stop> stops) {
		double best = Double.POSITIVE_INFINITY;
		for (Stop stop : stops) {
			best = Math.min(best, distance(point, stop.coord()));
		}
		return best;
	}

	private void register(Stop stop, List<Stop> placed, List<Candidate> candidates, List<Home> homes,
			double[] homeDistance, Set<Id<Link>> usedLinks) {
		if (!placed.contains(stop)) {
			placed.add(stop);
		}
		usedLinks.add(stop.link());
		for (Candidate candidate : candidates) {
			candidate.nearestStop = Math.min(candidate.nearestStop, distance(candidate.coord, stop.coord()));
		}
		for (int i = 0; i < homes.size(); i++) {
			homeDistance[i] = Math.min(homeDistance[i], distance(homes.get(i).coord(), stop.coord()));
		}
	}

	/** Moves an anchor to the nearest car link of the connected component that carries no stop yet. */
	private Stop place(Network network, Set<Id<Node>> connected, Anchor anchor, Set<Id<Link>> usedLinks,
			List<Stop> placed, int[] sequence, List<Anchor> uicSource, Result result) {
		Link chosen = null;
		Link preferred = anchor.preferredLink() == null ? null : network.getLinks().get(anchor.preferredLink());
		if (preferred != null && suitable(preferred, connected) && !usedLinks.contains(preferred.getId())) {
			chosen = preferred;
		} else {
			double best = Double.POSITIVE_INFINITY;
			for (Link link : network.getLinks().values()) {
				if (!suitable(link, connected) || usedLinks.contains(link.getId())) {
					continue;
				}
				double d = distanceToLink(anchor.coord(), link);
				if (d < best || (d == best && chosen != null
						&& link.getId().toString().compareTo(chosen.getId().toString()) < 0)) {
					best = d;
					chosen = link;
				}
			}
			if (chosen == null || best > config.anchorSnapDistance) {
				result.notes.add("Anchor '" + anchor.name() + "' skipped: no free car link in the depot component within "
						+ config.anchorSnapDistance + " m");
				return null;
			}
		}

		String uic = anchor.uic();
		if (uicSource != null) {
			uic = nearestAnchor(anchor.coord(), uicSource).map(Anchor::uic).orElse(uic);
		}
		int number = sequence[0]++;
		String id = uic + ":drt" + number + ".link:" + chosen.getId();
		String group = zoneOf(anchor.coord()).group();
		Stop stop = new Stop(id, anchor.name(), anchor.coord(), chosen.getId(), anchor.kind(), group,
				anchor.formerIds(), false);
		for (String former : anchor.formerIds()) {
			result.formerToStop.put(former, id);
		}
		return stop;
	}

	private static boolean suitable(Link link, Set<Id<Node>> connected) {
		return link.getAllowedModes().contains("car") && connected.contains(link.getFromNode().getId())
				&& connected.contains(link.getToNode().getId());
	}

	// ---- coverage ----

	private void measure(Network network, Set<Id<Node>> connected, List<Home> homes, Result result) {
		List<Stop> stops = result.stops;
		Map<Id<Node>, Double> walk = walkingDistances(network, stops);

		int n = homes.size();
		result.homeBeeline = new double[n];
		result.homeWalking = new double[n];
		result.homeGroup = new String[n];

		Map<String, List<Integer>> byGroup = new LinkedHashMap<>();
		for (int i = 0; i < n; i++) {
			Home home = homes.get(i);
			double beeline = nearestStopDistance(home.coord(), stops);
			result.homeBeeline[i] = beeline;

			double walking = Double.POSITIVE_INFINITY;
			Link homeLink = home.link() == null ? null : network.getLinks().get(home.link());
			List<Node> nodes = new ArrayList<>();
			if (homeLink != null && walkable(homeLink, walk)) {
				nodes.add(homeLink.getFromNode());
				nodes.add(homeLink.getToNode());
			} else {
				Node nearest = null;
				for (Node node : network.getNodes().values()) {
					if (walk.containsKey(node.getId()) && (nearest == null || distance(home.coord(), node.getCoord()) < distance(
							home.coord(), nearest.getCoord()))) {
						nearest = node;
					}
				}
				if (nearest != null) {
					nodes.add(nearest);
				}
			}
			for (Node node : nodes) {
				Double d = walk.get(node.getId());
				if (d != null) {
					walking = Math.min(walking, distance(home.coord(), node.getCoord()) + d);
				}
			}
			for (Stop stop : stops) {
				if (stop.link().equals(home.link())) {
					walking = Math.min(walking, distance(home.coord(), stop.coord()));
				}
			}
			result.homeWalking[i] = Math.max(walking, beeline);

			Zone zone = zoneOf(home.coord());
			String group = zone.inside() ? zone.group() : DrtStopGroups.OUTSIDE;
			result.homeGroup[i] = group;
			byGroup.computeIfAbsent(group, k -> new ArrayList<>()).add(i);
		}

		for (Map.Entry<String, List<Integer>> entry : byGroup.entrySet()) {
			Coverage coverage = new Coverage();
			double sumBeeline = 0.0;
			double sumWalking = 0.0;
			for (int i : entry.getValue()) {
				coverage.homes++;
				sumBeeline += result.homeBeeline[i];
				coverage.maxBeeline = Math.max(coverage.maxBeeline, result.homeBeeline[i]);
				if (result.homeBeeline[i] <= config.coverageRadius) {
					coverage.covered++;
				}
				if (Double.isFinite(result.homeWalking[i])) {
					sumWalking += result.homeWalking[i];
					coverage.maxWalking = Math.max(coverage.maxWalking, result.homeWalking[i]);
					if (result.homeWalking[i] <= config.coverageRadius * 1.3) {
						coverage.coveredByWalking++;
					}
				}
			}
			coverage.meanBeeline = sumBeeline / coverage.homes;
			coverage.meanWalking = sumWalking / coverage.homes;
			result.coverage.put(entry.getKey(), coverage);
		}

		// uncovered homes in groups of about 300 m
		List<Integer> uncovered = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			if (!DrtStopGroups.OUTSIDE.equals(result.homeGroup[i]) && result.homeBeeline[i] > config.coverageRadius) {
				uncovered.add(i);
			}
		}
		boolean[] used = new boolean[n];
		for (int seed : uncovered) {
			if (used[seed]) {
				continue;
			}
			double sx = 0.0;
			double sy = 0.0;
			int count = 0;
			double nearest = Double.POSITIVE_INFINITY;
			for (int other : uncovered) {
				if (!used[other] && distance(homes.get(seed).coord(), homes.get(other).coord()) <= config.clusterRadius) {
					used[other] = true;
					sx += homes.get(other).coord().getX();
					sy += homes.get(other).coord().getY();
					count++;
					nearest = Math.min(nearest, result.homeBeeline[other]);
				}
			}
			result.uncoveredAreas.add(new UncoveredArea(new Coord(sx / count, sy / count), count, nearest));
		}

		// coverage of the destinations by type and zone
		int dn = result.destinations.size();
		result.destinationDistance = new double[dn];
		Map<String, int[]> byType = new LinkedHashMap<>();
		for (int i = 0; i < dn; i++) {
			Destination d = result.destinations.get(i);
			result.destinationDistance[i] = nearestStopDistance(d.coord(), stops);
			Zone zone = zoneOf(d.coord());
			if (!zone.inside()) {
				continue;
			}
			int[] c = byType.computeIfAbsent(d.type() + "|" + zone.group(), k -> new int[4]);
			c[0]++;
			c[2] += d.visits();
			if (result.destinationDistance[i] <= config.coverageRadius) {
				c[1]++;
				c[3] += d.visits();
			}
		}
		for (Map.Entry<String, int[]> entry : byType.entrySet()) {
			String[] key = entry.getKey().split("\\|");
			int[] c = entry.getValue();
			result.destinationCoverage.add(new DestinationCoverage(key[0], key[1], c[0], c[1], c[2], c[3]));
		}

		// nearest-neighbour spacing
		List<Double> all = new ArrayList<>();
		List<Double> infill = new ArrayList<>();
		for (Stop stop : stops) {
			double nearest = Double.POSITIVE_INFINITY;
			for (Stop other : stops) {
				if (other != stop) {
					nearest = Math.min(nearest, distance(stop.coord(), other.coord()));
				}
			}
			if (Double.isFinite(nearest)) {
				all.add(nearest);
				if (KIND_INFILL.equals(stop.kind())) {
					infill.add(nearest);
				}
			}
		}
		result.allNearestNeighbour = all.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		result.infillNearestNeighbour = infill.stream().mapToDouble(Double::doubleValue).sorted().toArray();
	}

	private static boolean walkable(Link link, Map<Id<Node>, Double> walk) {
		return walk.containsKey(link.getFromNode().getId()) && walk.containsKey(link.getToNode().getId());
	}

	/** Estimated walking distance from every stop to every node, over the road network without directions. */
	private Map<Id<Node>, Double> walkingDistances(Network network, List<Stop> stops) {
		Map<Id<Node>, Double> dist = new HashMap<>();
		record Entry(Id<Node> node, double distance) {
		}
		PriorityQueue<Entry> queue = new PriorityQueue<>(Comparator.comparingDouble(Entry::distance));
		for (Stop stop : stops) {
			Link link = network.getLinks().get(stop.link());
			for (Node node : List.of(link.getFromNode(), link.getToNode())) {
				double d = distance(stop.coord(), node.getCoord());
				if (d < dist.getOrDefault(node.getId(), Double.POSITIVE_INFINITY)) {
					dist.put(node.getId(), d);
					queue.add(new Entry(node.getId(), d));
				}
			}
		}
		while (!queue.isEmpty()) {
			Entry entry = queue.poll();
			if (entry.distance() > dist.get(entry.node())) {
				continue;
			}
			Node node = network.getNodes().get(entry.node());
			List<Link> adjacent = new ArrayList<>(node.getOutLinks().values());
			adjacent.addAll(node.getInLinks().values());
			for (Link link : adjacent) {
				if (!link.getAllowedModes().contains("car")) {
					continue;
				}
				Node next = link.getFromNode().equals(node) ? link.getToNode() : link.getFromNode();
				double d = entry.distance() + link.getLength();
				if (d < dist.getOrDefault(next.getId(), Double.POSITIVE_INFINITY)) {
					dist.put(next.getId(), d);
					queue.add(new Entry(next.getId(), d));
				}
			}
		}
		return dist;
	}

	// ---- reporting helpers ----

	/** Fails when too few town homes have a stop within the coverage radius. */
	public void checkTownCoverage(Result result) {
		Coverage town = result.coverage.get(DrtStopGroups.TOWN);
		if (town != null && town.share() < config.minTownCoverage) {
			throw new IllegalStateException(String.format(
					"Only %.1f%% of the town homes have a stop within %.0f m, the required minimum is %.1f%%",
					100.0 * town.share(), config.coverageRadius, 100.0 * config.minTownCoverage));
		}
	}

	public static double percentile(double[] sorted, double q) {
		if (sorted.length == 0) {
			return Double.NaN;
		}
		return sorted[(int) Math.min(sorted.length - 1, Math.floor(q * sorted.length))];
	}
}
