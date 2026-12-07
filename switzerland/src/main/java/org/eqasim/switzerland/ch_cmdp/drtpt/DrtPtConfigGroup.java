package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.matsim.core.config.ReflectiveConfigGroup;

/**
 * Parameters of the DRT-as-part-of-PT extension (spec sections 4.1 to 4.4).
 *
 * <p>Every value that a later sensitivity sweep might change lives here, so that a
 * sweep needs no code change. The group is registered as optional: configurations
 * without a {@code drtPt} module (such as the S0 baseline) are not affected.
 *
 * <p>Fleet size, capacity, {@code maxWaitTime} and the {@code alpha}/{@code beta}
 * detour limits are not duplicated here: they live in the standard
 * {@code multiModeDrt} module and in the fleet file.
 */
public final class DrtPtConfigGroup extends ReflectiveConfigGroup {
	public static final String GROUP_NAME = "drtPt";

	/** Route id prefix that marks synthetic routes everywhere. Fixed by the spec, not a parameter. */
	public static final String SYNTHETIC_ROUTE_PREFIX = "drtsyn_";
	public static final String DRT_MODE = "drt";
	public static final String DRT_REJECTED_MODE = "drt_rejected";

	@Parameter
	@Comment("Switch for the whole extension. When false the module has no effect.")
	public boolean enabled = false;

	@Parameter
	@Comment("CSV with columns stopFacilityId,group (town or corridor), relative to the config file.")
	public String stopGroupsPath = "stop_groups.csv";

	@Parameter
	@Comment("Stop facilities of the DRT stops (GenerateDrtStops), relative to the config file.")
	public String stopFacilitiesPath = "drt_stop_facilities.xml.gz";

	@Parameter
	@Comment("CSV formerStopFacilityId,stopFacilityId: which DRT stop replaces each former bus stop facility.")
	public String formerToStopPath = "former_to_stop.csv";

	@Parameter
	@Comment("CSV of the transfer relations removed from the mobsim schedule, re-added in the routing copy.")
	public String removedTransferTimesPath = "removed_transfer_times.csv";

	@Parameter
	@Comment("Name of the rail interchange stop, where the ride time is padded (garePaddingMinutes).")
	public String garePaddingStopName = "Avenches, gare";

	// ---- DRT stops (step 1, generated like the Uvrier SmartShuttle pilot) ----

	@Parameter
	@Comment("Target spacing of virtual infill stops in metres.")
	public double stopSpacing = 150.0;

	@Parameter
	@Comment("Every home should have a stop within this beeline distance in metres.")
	public double coverageRadius = 150.0;

	@Parameter
	@Comment("Infill stops only on car links with a freespeed up to this value in km/h.")
	public double maxStopSpeedKmh = 30.0;

	@Parameter
	@Comment("An infill or education stop closer than this to another stop is dropped (metres).")
	public double minInfillDistance = 75.0;

	@Parameter
	@Comment("Repair pass in town only: uncovered clusters of homes may get a stop on links up to this speed "
			+ "in km/h. Such stops are flagged needs_marking (a sign is needed on a faster road).")
	public double repairMaxSpeedKmh = 50.0;

	@Parameter
	@Comment("The repair pass only serves clusters with at least this many uncovered homes.")
	public int repairMinClusterHomes = 5;

	@Parameter
	@Comment("Uncovered homes within this distance in metres form one cluster.")
	public double clusterRadius = 300.0;

	@Parameter
	@Comment("The stop generator stops and reports if it would create more stops than this.")
	public int maxStops = 100;

	@Parameter
	@Comment("Minimum share of town homes within coverageRadius of a stop. The generator fails below it.")
	public double minTownCoverage = 0.90;

	@Parameter
	@Comment("Links shorter than this (metres) do not carry a stop.")
	public double minStopLinkLength = 20.0;

	@Parameter
	@Comment("An anchor (existing stop or school) is moved to the nearest suitable link within this distance (metres).")
	public double anchorSnapDistance = 200.0;

	@Parameter
	@Comment("Education facilities closer than this (metres) form one school site.")
	public double educationClusterRadius = 150.0;

	@Parameter
	@Comment("A school site needs at least this many education facilities to count as a key destination "
			+ "(single entries in the register are mostly small institutions).")
	public int educationMinFacilities = 2;

	@Parameter
	@Comment("Destination anchors: an uncovered cluster of non-home activity locations gets a stop if it has at least "
			+ "this many locations ...")
	public int destinationMinLocations = 3;

	@Parameter
	@Comment("... or at least this many visits by the sample. Visits are plan activities of the 10% sample; clusters "
			+ "are ranked by visits.")
	public int destinationMinVisits = 20;

	@Parameter
	@Comment("Town centres as 'x,y;x,y'. The first is the main town (radius townRadius), the others are "
			+ "hamlets (radius villageCoreRadius). Stops are grouped by location relative to these centres.")
	public String townCentres = "2569704,1192683;2569512,1189198";

	@Parameter
	@Comment("Corridor village centres as 'x,y;x,y' (radius villageCoreRadius).")
	public String corridorCentres = "2568078,1200554;2566433,1198928;2565135,1197368;2565857,1195072";

	@Parameter
	@Comment("Radius in metres around the main town centre where infill stops are allowed.")
	public double townRadius = 2500.0;

	@Parameter
	@Comment("Radius in metres around a hamlet or corridor village centre where infill stops are allowed.")
	public double villageCoreRadius = 450.0;

	// ---- pseudo schedule (4.1) ----

	@Parameter
	@Comment("Raw DRT observations of this many past iterations are pooled before the wait quantile and the "
			+ "rejection rate are computed. There is no second smoothing on top of the pooled estimates.")
	public int poolIterations = 10;

	@Parameter
	@Comment("Boundaries in seconds of the coarse time periods, comma separated (3 boundaries give 4 periods). "
			+ "Written by PrepareDrtPtScenario from the departures of the removed lines.")
	public String periodBoundaries = "30600,45000,59400";

	@Parameter
	@Comment("Wait statistic per (pair, bin): quantile or mean.")
	public String waitStatistic = "quantile";

	@Parameter
	@Comment("Quantile of the observed waits used when waitStatistic = quantile.")
	public double waitQuantile = 0.75;

	@Parameter
	@Comment("Minimum observations a fallback level needs before it is used.")
	public int minObs = 3;

	@Parameter
	@Comment("Prior ride time = free-flow car time times this factor.")
	public double detourFactor = 1.3;

	@Parameter
	@Comment("Prior expected wait in minutes (iteration 0 or no data).")
	public double priorWaitMinutes = 5.0;

	@Parameter
	@Comment("Stop pairs closer than this (metres, straight line) get no synthetic line.")
	public double minPairDistance = 300.0;

	@Parameter
	@Comment("Transport mode of the synthetic routes. With mode mapping off it only matters for the mode to mode "
			+ "transfer penalties: bus gives a DRT boarding the penalty of a bus boarding. Synthetic routes are "
			+ "recognised by their id prefix drtsyn_, never by this mode.")
	public String syntheticTransportMode = "bus";

	@Parameter
	@Comment("Minutes added to the ride time of legs that end at the rail interchange stop.")
	public double garePaddingMinutes = 5.0;

	@Parameter
	@Comment("Count each rejection as a wait observation of maxWaitTime.")
	public boolean rejectedAsMaxWait = true;

	@Parameter
	@Comment("Distance class boundaries in metres, comma separated. Two boundaries give three classes.")
	public String distanceClassBoundaries = "1500,4000";

	@Parameter
	@Comment("Freeze W, T and r after this iteration. Negative means never.")
	public int freezeAfterIteration = -1;

	// ---- rejection fallback (4.4) ----

	@Parameter
	@Comment("Teleport time of a rejected leg = factor * unshared ride time + fixed seconds.")
	public double rejectionTimeFactor = 2.0;

	@Parameter
	@Comment("Fixed seconds added to the teleport time of a rejected leg.")
	public double rejectionFixedSeconds = 600.0;

	// ---- utility (4.3) ----

	@Parameter
	@Comment("Utility added per DRT leg. Neutral by default, so DRT counts like a bus.")
	public double drtConstant = 0.0;

	@Parameter
	@Comment("Multiplier on the expected DRT waiting time in the utility. Neutral by default.")
	public double drtWaitMultiplier = 1.0;

	// ---- fare (4.3) ----

	@Parameter
	@Comment("Supplement in CHF charged per DRT leg on top of the normal PT fare. The DRT leg is "
			+ "otherwise priced like the bus stop pair it replaces. Charged regardless of subscriptions "
			+ "and not subject to the maximum fare. Neutral by default.")
	public double drtFareSurcharge = 0.0;

	public DrtPtConfigGroup() {
		super(GROUP_NAME);
	}

	/** Parses 'x,y;x,y' into coordinates. */
	public static java.util.List<org.matsim.api.core.v01.Coord> parseCoords(String text) {
		java.util.List<org.matsim.api.core.v01.Coord> result = new java.util.ArrayList<>();
		if (text == null || text.isBlank()) {
			return result;
		}
		for (String pair : text.split(";")) {
			String[] xy = pair.trim().split(",");
			if (xy.length != 2) {
				throw new IllegalArgumentException("Coordinate must be 'x,y', got '" + pair + "'");
			}
			result.add(new org.matsim.api.core.v01.Coord(Double.parseDouble(xy[0].trim()),
					Double.parseDouble(xy[1].trim())));
		}
		return result;
	}

	/** Boundaries parsed from {@link #distanceClassBoundaries}, ascending. */
	public double[] distanceBoundaries() {
		if (distanceClassBoundaries == null || distanceClassBoundaries.isBlank()) {
			return new double[0];
		}
		String[] parts = distanceClassBoundaries.split(",");
		double[] result = new double[parts.length];
		for (int i = 0; i < parts.length; i++) {
			result[i] = Double.parseDouble(parts[i].trim());
		}
		for (int i = 1; i < result.length; i++) {
			if (result[i] <= result[i - 1]) {
				throw new IllegalArgumentException("distanceClassBoundaries must be strictly ascending");
			}
		}
		return result;
	}

	/** Boundaries of the coarse time periods in seconds, ascending. */
	public double[] periodBoundaryTimes() {
		if (periodBoundaries == null || periodBoundaries.isBlank()) {
			return new double[0];
		}
		return java.util.Arrays.stream(periodBoundaries.split(",")).map(String::trim).mapToDouble(Double::parseDouble)
				.toArray();
	}

	public int periodCount() {
		return periodBoundaryTimes().length + 1;
	}

	/** Index of the coarse period of a time of day (0 = first period). */
	public int period(double time_s) {
		double[] boundaries = periodBoundaryTimes();
		int index = 0;
		while (index < boundaries.length && time_s >= boundaries[index]) {
			index++;
		}
		return index;
	}

	/** Index of the distance class of a trip of the given length (0 = shortest). */
	public int distanceClass(double distance_m) {
		double[] boundaries = distanceBoundaries();
		int index = 0;
		while (index < boundaries.length && distance_m >= boundaries[index]) {
			index++;
		}
		return index;
	}

	@Override
	protected void checkConsistency(org.matsim.core.config.Config config) {
		super.checkConsistency(config);
		if (poolIterations < 1) {
			throw new IllegalArgumentException("drtPt.poolIterations must be at least 1, got " + poolIterations);
		}
		double[] periods = periodBoundaryTimes();
		for (int i = 1; i < periods.length; i++) {
			if (periods[i] <= periods[i - 1]) {
				throw new IllegalArgumentException("drtPt.periodBoundaries must be strictly ascending");
			}
		}
		if (waitQuantile <= 0.0 || waitQuantile >= 1.0) {
			throw new IllegalArgumentException("drtPt.waitQuantile must be in (0, 1), got " + waitQuantile);
		}
		if (!waitStatistic.equals("quantile") && !waitStatistic.equals("mean")) {
			throw new IllegalArgumentException("drtPt.waitStatistic must be quantile or mean, got " + waitStatistic);
		}
		if (minObs < 1) {
			throw new IllegalArgumentException("drtPt.minObs must be at least 1");
		}
		distanceBoundaries();
	}
}
