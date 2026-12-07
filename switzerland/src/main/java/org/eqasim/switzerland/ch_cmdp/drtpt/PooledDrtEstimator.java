package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The research core of the pseudo schedule (spec 4.1): estimates the expected wait W, the rejection rate r and the
 * ride time T of the DRT from the raw observations of the last {@code poolIterations} iterations.
 *
 * <ul>
 * <li><b>Pooling</b>: the raw observations of the last {@code poolIterations} iterations are pooled, then the wait
 * quantile (or mean) and the rejection rate are computed from the pooled sample. There is no second smoothing on top
 * of the pooled estimates.</li>
 * <li><b>Keys</b>: origin group x coarse time period (not per 30-minute bin). A stop pair is used only when its pooled
 * number of observations is at least {@code minObs}.</li>
 * <li><b>Levels</b> (first one with at least {@code minObs}): 1 pair and period, 2 origin group and period,
 * 3 origin group over all periods, 4 all observations, 5 prior.</li>
 * <li><b>Ride time</b>: T = free-flow time of the pair times the observed ratio ride / free-flow, pooled by origin
 * group and period (levels 2 to 4, prior {@code detourFactor}).</li>
 * <li><b>Rejections</b> count as a wait observation of {@code maxWaitTime} when {@code rejectedAsMaxWait}, and enter
 * the rejection rate as requests that were rejected.</li>
 * </ul>
 */
public class PooledDrtEstimator {
	/** Below this relative step a change of W is not counted when looking for oscillation. */
	public static final double OSCILLATION_RELATIVE_STEP = 0.05;
	private static final int OSCILLATION_WINDOW = 5;

	public enum Level {
		PAIR_PERIOD(1), GROUP_PERIOD(2), GROUP(3), ALL(4), PRIOR(5);

		public final int number;

		Level(int number) {
			this.number = number;
		}
	}

	/** One DRT request of one iteration. Wait and ride are in seconds. */
	public record Observation(String originGroup, int period, String fromStop, String toStop, double wait_s,
			double ride_s, double freeFlow_s, boolean rejected) {
	}

	public record Estimate(double value, int nObs, Level level) {
	}

	/** The estimate of one (origin group, period) cell, used for the convergence log. */
	public record Cell(String group, int period, Estimate waitEstimate, Estimate rejectionEstimate,
			Estimate rideRatioEstimate) {
	}

	public static class Diagnostics {
		public int iteration;
		public int pooledIterations;
		public int pooledRequests;
		public final Map<Level, Integer> waitLevels = new EnumMap<>(Level.class);
		public final Map<Level, Integer> rejectionLevels = new EnumMap<>(Level.class);
		public final List<Cell> cells = new ArrayList<>();
		public double meanAbsDeltaWait_s = Double.NaN;
		public double meanAbsDeltaRejection = Double.NaN;
		public int oscillatingCells;
	}

	private final DrtPtConfigGroup config;
	private final double maxWait_s;
	private final Deque<Map.Entry<Integer, List<Observation>>> window = new ArrayDeque<>();

	// aggregates of the pooled window
	private final Map<String, List<Observation>> byPairPeriod = new HashMap<>();
	private final Map<String, List<Observation>> byGroupPeriod = new HashMap<>();
	private final Map<String, List<Observation>> byGroup = new HashMap<>();
	private final List<Observation> all = new ArrayList<>();

	// the cell-level estimates only change in addIteration; the replanning reads them from many threads
	private final Map<String, Estimate> cellCache = new ConcurrentHashMap<>();

	private final Map<String, List<Double>> waitHistory = new LinkedHashMap<>();
	private Map<String, double[]> previousCells = null;

	public PooledDrtEstimator(DrtPtConfigGroup config, double maxWait_s) {
		this.config = config;
		this.maxWait_s = maxWait_s;
	}

	/** Adds the observations of an iteration and drops the iterations beyond the pool window. */
	public void addIteration(int iteration, List<Observation> observations) {
		window.addLast(Map.entry(iteration, List.copyOf(observations)));
		while (window.size() > config.poolIterations) {
			window.removeFirst();
		}
		rebuild();
	}

	private void rebuild() {
		cellCache.clear();
		byPairPeriod.clear();
		byGroupPeriod.clear();
		byGroup.clear();
		all.clear();
		for (Map.Entry<Integer, List<Observation>> entry : window) {
			for (Observation o : entry.getValue()) {
				byPairPeriod.computeIfAbsent(pairPeriodKey(o.originGroup(), o.period(), o.fromStop(), o.toStop()),
						k -> new ArrayList<>()).add(o);
				byGroupPeriod.computeIfAbsent(groupPeriodKey(o.originGroup(), o.period()), k -> new ArrayList<>()).add(o);
				byGroup.computeIfAbsent(o.originGroup(), k -> new ArrayList<>()).add(o);
				all.add(o);
			}
		}
	}

	private static String pairPeriodKey(String group, int period, String from, String to) {
		return group + "|" + period + "|" + from + "|" + to;
	}

	private static String groupPeriodKey(String group, int period) {
		return group + "|" + period;
	}

	public int pooledIterations() {
		return window.size();
	}

	public int pooledRequests() {
		return all.size();
	}

	// ---- expected wait W ----

	/** Expected wait in seconds. */
	public Estimate wait(String group, int period, String from, String to) {
		List<Observation> cell = byPairPeriod.getOrDefault(pairPeriodKey(group, period, from, to), List.of());
		Estimate estimate = waitFrom(cell, Level.PAIR_PERIOD);
		if (estimate != null) {
			return estimate;
		}
		return waitOfCell(group, period);
	}

	private Estimate waitOfCell(String group, int period) {
		return cellCache.computeIfAbsent("w|" + groupPeriodKey(group, period), k -> computeWaitOfCell(group, period));
	}

	private Estimate computeWaitOfCell(String group, int period) {
		Estimate estimate = waitFrom(byGroupPeriod.getOrDefault(groupPeriodKey(group, period), List.of()),
				Level.GROUP_PERIOD);
		if (estimate == null) {
			estimate = waitFrom(byGroup.getOrDefault(group, List.of()), Level.GROUP);
		}
		if (estimate == null) {
			estimate = waitFrom(all, Level.ALL);
		}
		return estimate != null ? estimate : new Estimate(config.priorWaitMinutes * 60.0, 0, Level.PRIOR);
	}

	private Estimate waitFrom(List<Observation> observations, Level level) {
		double[] waits = observations.stream().filter(o -> !o.rejected() || config.rejectedAsMaxWait)
				.mapToDouble(o -> o.rejected() ? maxWait_s : o.wait_s()).toArray();
		if (waits.length < config.minObs) {
			return null;
		}
		double value = "mean".equals(config.waitStatistic) ? Arrays.stream(waits).average().orElseThrow()
				: quantile(waits, config.waitQuantile);
		return new Estimate(value, waits.length, level);
	}

	/** Nearest-rank quantile of a sample. */
	public static double quantile(double[] sample, double q) {
		double[] sorted = sample.clone();
		Arrays.sort(sorted);
		int index = (int) Math.ceil(q * sorted.length) - 1;
		return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
	}

	// ---- rejection rate r ----

	/** Expected share of requests that are rejected, between 0 and 1. */
	public Estimate rejection(String group, int period, String from, String to) {
		Estimate estimate = rejectionFrom(byPairPeriod.getOrDefault(pairPeriodKey(group, period, from, to), List.of()),
				Level.PAIR_PERIOD);
		if (estimate != null) {
			return estimate;
		}
		return rejectionOfCell(group, period);
	}

	private Estimate rejectionOfCell(String group, int period) {
		return cellCache.computeIfAbsent("r|" + groupPeriodKey(group, period),
				k -> computeRejectionOfCell(group, period));
	}

	private Estimate computeRejectionOfCell(String group, int period) {
		Estimate estimate = rejectionFrom(byGroupPeriod.getOrDefault(groupPeriodKey(group, period), List.of()),
				Level.GROUP_PERIOD);
		if (estimate == null) {
			estimate = rejectionFrom(byGroup.getOrDefault(group, List.of()), Level.GROUP);
		}
		if (estimate == null) {
			estimate = rejectionFrom(all, Level.ALL);
		}
		return estimate != null ? estimate : new Estimate(0.0, 0, Level.PRIOR);
	}

	private Estimate rejectionFrom(List<Observation> observations, Level level) {
		if (observations.size() < config.minObs) {
			return null;
		}
		long rejected = observations.stream().filter(Observation::rejected).count();
		return new Estimate((double) rejected / observations.size(), observations.size(), level);
	}

	// ---- ride time T ----

	/** Observed ride time over free-flow time, pooled by origin group and period. Prior: detourFactor. */
	public Estimate rideRatio(String group, int period) {
		return cellCache.computeIfAbsent("t|" + groupPeriodKey(group, period), k -> computeRideRatio(group, period));
	}

	private Estimate computeRideRatio(String group, int period) {
		Estimate estimate = ratioFrom(byGroupPeriod.getOrDefault(groupPeriodKey(group, period), List.of()),
				Level.GROUP_PERIOD);
		if (estimate == null) {
			estimate = ratioFrom(byGroup.getOrDefault(group, List.of()), Level.GROUP);
		}
		if (estimate == null) {
			estimate = ratioFrom(all, Level.ALL);
		}
		return estimate != null ? estimate : new Estimate(config.detourFactor, 0, Level.PRIOR);
	}

	private Estimate ratioFrom(List<Observation> observations, Level level) {
		double ride = 0.0;
		double freeFlow = 0.0;
		int n = 0;
		for (Observation o : observations) {
			if (!o.rejected() && o.ride_s() > 0.0 && o.freeFlow_s() > 0.0) {
				ride += o.ride_s();
				freeFlow += o.freeFlow_s();
				n++;
			}
		}
		return n < config.minObs ? null : new Estimate(ride / freeFlow, n, level);
	}

	/** Expected ride time in seconds: the pair's free-flow time times the pooled observed ratio. */
	public double rideTime(String group, int period, double pairFreeFlow_s) {
		return pairFreeFlow_s * rideRatio(group, period).value();
	}

	// ---- diagnostics ----

	/**
	 * Level counts over all given (origin group, from, to) pairs and all periods, the estimates of the
	 * (origin group, period) cells, and the change since the previous call (the convergence indicator).
	 */
	public Diagnostics diagnostics(int iteration, Collection<String> groups, List<String[]> pairs) {
		Diagnostics d = new Diagnostics();
		d.iteration = iteration;
		d.pooledIterations = pooledIterations();
		d.pooledRequests = pooledRequests();
		for (Level level : Level.values()) {
			d.waitLevels.put(level, 0);
			d.rejectionLevels.put(level, 0);
		}

		TreeSet<String> allGroups = new TreeSet<>(groups);
		all.forEach(o -> allGroups.add(o.originGroup()));

		for (String[] pair : pairs) {
			for (String group : allGroups) {
				for (int period = 0; period < config.periodCount(); period++) {
					d.waitLevels.merge(wait(group, period, pair[0], pair[1]).level(), 1, Integer::sum);
					d.rejectionLevels.merge(rejection(group, period, pair[0], pair[1]).level(), 1, Integer::sum);
				}
			}
		}

		Map<String, double[]> cells = new LinkedHashMap<>();
		for (String group : allGroups) {
			for (int period = 0; period < config.periodCount(); period++) {
				Estimate w = waitOfCell(group, period);
				Estimate r = rejectionOfCell(group, period);
				d.cells.add(new Cell(group, period, w, r, rideRatio(group, period)));
				cells.put(groupPeriodKey(group, period), new double[] { w.value(), r.value() });
				waitHistory.computeIfAbsent(groupPeriodKey(group, period), k -> new ArrayList<>()).add(w.value());
			}
		}

		if (previousCells != null) {
			double sumW = 0.0;
			double sumR = 0.0;
			int n = 0;
			for (Map.Entry<String, double[]> entry : cells.entrySet()) {
				double[] before = previousCells.get(entry.getKey());
				if (before != null) {
					sumW += Math.abs(entry.getValue()[0] - before[0]);
					sumR += Math.abs(entry.getValue()[1] - before[1]);
					n++;
				}
			}
			if (n > 0) {
				d.meanAbsDeltaWait_s = sumW / n;
				d.meanAbsDeltaRejection = sumR / n;
			}
		}
		previousCells = cells;

		d.oscillatingCells = (int) waitHistory.values().stream().filter(PooledDrtEstimator::oscillates).count();
		return d;
	}

	/** True if the last changes of W alternate in sign and are not negligible. */
	static boolean oscillates(List<Double> history) {
		if (history.size() < OSCILLATION_WINDOW) {
			return false;
		}
		List<Double> tail = history.subList(history.size() - OSCILLATION_WINDOW, history.size());
		int lastSign = 0;
		for (int i = 1; i < tail.size(); i++) {
			double delta = tail.get(i) - tail.get(i - 1);
			double reference = Math.max(1e-9, Math.abs(tail.get(i - 1)));
			if (Math.abs(delta) < OSCILLATION_RELATIVE_STEP * reference) {
				return false;
			}
			int sign = delta > 0 ? 1 : -1;
			if (sign == lastSign) {
				return false;
			}
			lastSign = sign;
		}
		return true;
	}

	/** Appends one row to the convergence file; writes the header first. */
	public static void appendConvergence(Path file, Diagnostics d) throws IOException {
		boolean header = !Files.exists(file);
		try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				StandardOpenOption.APPEND)) {
			if (header) {
				writer.write("iteration,pooledIterations,pooledRequests,wait_pair_period,wait_group_period,wait_group,"
						+ "wait_all,wait_prior,rej_pair_period,rej_group_period,rej_group,rej_all,rej_prior,"
						+ "meanAbsDeltaWait_s,meanAbsDeltaRejection,oscillatingCells\n");
			}
			StringBuilder row = new StringBuilder();
			row.append(d.iteration).append(',').append(d.pooledIterations).append(',').append(d.pooledRequests);
			for (Level level : Level.values()) {
				row.append(',').append(d.waitLevels.get(level));
			}
			for (Level level : Level.values()) {
				row.append(',').append(d.rejectionLevels.get(level));
			}
			row.append(String.format(Locale.ROOT, ",%s,%s,%d%n", d.meanAbsDeltaWait_s, d.meanAbsDeltaRejection,
					d.oscillatingCells));
			writer.write(row.toString());
		}
	}

	/** One row per (origin group, period) cell: estimate, number of observations, level. */
	public static void writeCells(Path file, Diagnostics d) throws IOException {
		try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
			writer.write("group,period,wait_s,wait_nObs,wait_level,rejection,rejection_nRequests,rejection_level,"
					+ "rideRatio,rideRatio_nObs,rideRatio_level\n");
			for (Cell c : d.cells) {
				writer.write(String.format(Locale.ROOT, "%s,%d,%.1f,%d,%d,%.4f,%d,%d,%.4f,%d,%d%n", c.group(), c.period(),
						c.waitEstimate().value(), c.waitEstimate().nObs(), c.waitEstimate().level().number,
						c.rejectionEstimate().value(), c.rejectionEstimate().nObs(),
						c.rejectionEstimate().level().number, c.rideRatioEstimate().value(),
						c.rideRatioEstimate().nObs(), c.rideRatioEstimate().level().number));
			}
		}
	}
}
