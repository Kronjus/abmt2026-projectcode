package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.matsim.api.core.v01.Id;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;
import org.matsim.vehicles.Vehicles;

/**
 * Builds the <b>routing copy</b> of the schedule: the base schedule (without lines 533 and 540) plus one synthetic line
 * for every ordered pair of DRT stops (spec 4.1). The routing copy is only used to build the SwissRailRaptor data. The
 * schedule that the mobsim sees is never changed, and neither is its vehicle container.
 *
 * <p>For a stop pair with expected wait W the line has a departure every {@code 2 W}, so that RAPTOR's implicit average
 * wait is W, and an in-vehicle time T. Each pair has its own fixed phase (a hash of its id), so that the departures of
 * different pairs are not synchronised like a clock-face timetable; RAPTOR's average wait of half a headway assumes
 * arrivals at random times. W and T come from {@link Times} and differ by origin group and coarse period.
 * Legs that end at the rail interchange stop get {@code garePaddingMinutes} added to T, so that the connection to the
 * train holds.
 */
public final class SyntheticScheduleBuilder {
	private SyntheticScheduleBuilder() {
	}

	/** A DRT stop and the group (town or corridor) of its location. */
	public record DrtStop(TransitStopFacility facility, String group) {
	}

	/** Expected waiting and in-vehicle time of a stop pair in a period. */
	public interface Times {
		double wait_s(String group, int period, TransitStopFacility from, TransitStopFacility to);

		double ride_s(String group, int period, TransitStopFacility from, TransitStopFacility to);
	}

	public static class Result {
		public TransitSchedule routingSchedule;
		public Vehicles vehicles;
		public int lines;
		public long departures;
		public int shortPairsSkipped;
		public int transfersReadded;
	}

	/**
	 * @param base          the schedule of the mobsim, not modified
	 * @param baseVehicles  the transit vehicles of the mobsim, not modified
	 * @param stops         the DRT stops (new facilities, not in the base schedule)
	 * @param formerToStop  former bus stop facility id to the DRT stop that replaces it
	 * @param removedTransfers the transfer relations taken out of the base schedule in step 1
	 */
	public static Result build(TransitSchedule base, Vehicles baseVehicles, Collection<DrtStop> stops, Times times,
			Map<String, String> formerToStop, List<PrepareDrtPtScenario.TransferTime> removedTransfers,
			DrtPtConfigGroup config, double serviceBegin, double serviceEnd) {
		TransitScheduleFactory factory = new TransitScheduleFactoryImpl();
		Result result = new Result();

		// --- the routing copy of the schedule: facilities, lines and transfer times of the base, shared objects
		TransitSchedule copy = factory.createTransitSchedule();
		for (TransitStopFacility facility : base.getFacilities().values()) {
			copy.addStopFacility(facility);
		}
		for (TransitLine line : base.getTransitLines().values()) {
			copy.addTransitLine(line);
		}
		var iterator = base.getMinimalTransferTimes().iterator();
		while (iterator.hasNext()) {
			iterator.next();
			copy.getMinimalTransferTimes().set(iterator.getFromStopId(), iterator.getToStopId(), iterator.getSeconds());
		}

		// --- its own vehicle container, so that the one of the mobsim is untouched
		Vehicles vehicles = VehicleUtils.createVehiclesContainer();
		for (VehicleType type : baseVehicles.getVehicleTypes().values()) {
			vehicles.addVehicleType(type);
		}
		for (Vehicle vehicle : baseVehicles.getVehicles().values()) {
			vehicles.addVehicle(vehicle);
		}
		VehicleType dummyType = baseVehicles.getVehicleTypes().values().iterator().next();

		for (DrtStop stop : stops) {
			TransitStopFacility existing = copy.getFacilities().get(stop.facility().getId());
			if (existing == null) {
				copy.addStopFacility(stop.facility());
			} else if (existing != stop.facility()) {
				// the facilities of the DRT stops may already be in the schedule of the mobsim (the fare and the
				// utility look the stops up there), but then it must be the same object
				throw new IllegalStateException("DRT stop " + stop.facility().getId()
						+ " is already in the base schedule as a different facility");
			}
		}

		// --- one synthetic line per ordered pair above the minimum distance
		double[] boundaries = config.periodBoundaryTimes();
		int periods = config.periodCount();

		for (DrtStop from : stops) {
			for (DrtStop to : stops) {
				if (from == to) {
					continue;
				}
				double distance = CoordUtils.calcEuclideanDistance(from.facility().getCoord(), to.facility().getCoord());
				if (distance <= config.minPairDistance) {
					result.shortPairsSkipped++;
					continue;
				}

				String id = SyntheticIds.PREFIX + from.facility().getId() + "_" + to.facility().getId();
				TransitLine line = factory.createTransitLine(Id.create(id, TransitLine.class));

				// the ride time of the first period gives the stop offsets, the departures differ by period
				// (the offsets of one route are fixed, so use the mean over the periods)
				double rideSum = 0.0;
				for (int period = 0; period < periods; period++) {
					rideSum += times.ride_s(from.group(), period, from.facility(), to.facility());
				}
				double ride = Math.max(60.0, rideSum / periods);
				if (config.garePaddingStopName.equals(to.facility().getName())) {
					ride += config.garePaddingMinutes * 60.0;
				}

				List<TransitRouteStop> routeStops = List.of(factory.createTransitRouteStop(from.facility(), 0.0, 0.0),
						factory.createTransitRouteStop(to.facility(), ride, ride));
				var networkRoute = RouteUtils.createLinkNetworkRouteImpl(from.facility().getLinkId(), List.of(),
						to.facility().getLinkId());
				TransitRoute route = factory.createTransitRoute(Id.create(id, TransitRoute.class), networkRoute, routeStops,
						config.syntheticTransportMode);

				Vehicle vehicle = vehicles.getFactory().createVehicle(Id.createVehicleId(id), dummyType);
				vehicles.addVehicle(vehicle);

				int index = 0;
				for (int period = 0; period < periods; period++) {
					double begin = period == 0 ? serviceBegin : Math.max(serviceBegin, boundaries[period - 1]);
					double end = period == periods - 1 ? serviceEnd : Math.min(serviceEnd, boundaries[period]);
					double headway = Math.max(60.0, 2.0 * times.wait_s(from.group(), period, from.facility(), to.facility()));
					double phase = phase(id, period, headway);
					for (double t = begin + phase; t < end; t += headway) {
						Departure departure = factory.createDeparture(Id.create(id + "_" + index++, Departure.class), t);
						departure.setVehicleId(vehicle.getId());
						route.addDeparture(departure);
						result.departures++;
					}
				}

				line.addRoute(route);
				copy.addTransitLine(line);
				result.lines++;
			}
		}

		// --- transfer relations removed in step 1: both ends mapped to the DRT stop that replaces the former stop
		Set<Id<TransitStopFacility>> served = new HashSet<>();
		for (TransitLine line : copy.getTransitLines().values()) {
			for (TransitRoute route : line.getRoutes().values()) {
				for (TransitRouteStop routeStop : route.getStops()) {
					served.add(routeStop.getStopFacility().getId());
				}
			}
		}
		for (PrepareDrtPtScenario.TransferTime transfer : removedTransfers) {
			Id<TransitStopFacility> from = Id.create(formerToStop.getOrDefault(transfer.from().toString(),
					transfer.from().toString()), TransitStopFacility.class);
			Id<TransitStopFacility> to = Id.create(formerToStop.getOrDefault(transfer.to().toString(),
					transfer.to().toString()), TransitStopFacility.class);
			if (from.equals(to) || !served.contains(from) || !served.contains(to)) {
				continue;
			}
			if (Double.isNaN(copy.getMinimalTransferTimes().get(from, to))) {
				copy.getMinimalTransferTimes().set(from, to, transfer.seconds());
				result.transfersReadded++;
			}
		}

		result.routingSchedule = copy;
		result.vehicles = vehicles;
		return result;
	}

	/**
	 * Phase of the departures of a pair inside a period, in [0, headway). Drawn from a generator seeded with the pair
	 * id (and the period), so that runs are reproducible and different pairs are not synchronised.
	 * {@code String.hashCode} is specified by the language, so the seed is the same on every JVM.
	 */
	public static double phase(String pairId, int period, double headway) {
		long seed = pairId.hashCode() * 1_000_003L + period;
		return Math.floor(new java.util.Random(seed).nextDouble() * headway);
	}

	/** Recognition of synthetic lines and routes, by id prefix only. */
	public static final class SyntheticIds {
		public static final String PREFIX = DrtPtConfigGroup.SYNTHETIC_ROUTE_PREFIX;

		private SyntheticIds() {
		}

		public static boolean isSynthetic(Id<?> id) {
			return id.toString().startsWith(PREFIX);
		}
	}

	/** The prior of the spec: expected wait {@code priorWaitMinutes}, ride time free-flow time times {@code detourFactor}. */
	public static Times prior(DrtPtConfigGroup config, FreeFlowLookup freeFlow) {
		return new Times() {
			@Override
			public double wait_s(String group, int period, TransitStopFacility from, TransitStopFacility to) {
				return config.priorWaitMinutes * 60.0;
			}

			@Override
			public double ride_s(String group, int period, TransitStopFacility from, TransitStopFacility to) {
				return freeFlow.freeFlow_s(from, to) * config.detourFactor;
			}
		};
	}

	/** Free-flow time between two stops. */
	public interface FreeFlowLookup {
		double freeFlow_s(TransitStopFacility from, TransitStopFacility to);
	}

	/** All stops of a list, for the callers that only have facilities. */
	public static List<DrtStop> stops(Collection<TransitStopFacility> facilities, Map<String, String> groups) {
		List<DrtStop> list = new ArrayList<>();
		for (TransitStopFacility facility : facilities) {
			list.add(new DrtStop(facility, groups.getOrDefault(facility.getId().toString(), DrtStopGroups.TOWN)));
		}
		return list;
	}
}
