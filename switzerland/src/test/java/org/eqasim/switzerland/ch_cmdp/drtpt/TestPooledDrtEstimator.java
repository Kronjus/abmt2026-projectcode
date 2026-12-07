package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Diagnostics;
import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Estimate;
import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Level;
import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Observation;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class TestPooledDrtEstimator {
	private static final double MAX_WAIT = 900.0;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private DrtPtConfigGroup config;

	@Before
	public void setUp() {
		config = new DrtPtConfigGroup();
		config.minObs = 3;
		config.waitQuantile = 0.75;
		config.poolIterations = 10;
		config.periodBoundaries = "30600,45000,59400"; // 4 periods
		config.priorWaitMinutes = 5.0;
		config.detourFactor = 1.3;
		config.rejectedAsMaxWait = true;
	}

	private static Observation served(String group, int period, String from, String to, double wait, double ride,
			double freeFlow) {
		return new Observation(group, period, from, to, wait, ride, freeFlow, false);
	}

	private static Observation rejected(String group, int period, String from, String to) {
		return new Observation(group, period, from, to, 0.0, 0.0, 1000.0, true);
	}

	/** Ten served requests in town, period 1, waits 60 to 600 s, on ten different pairs. */
	private List<Observation> tenWaits() {
		List<Observation> list = new ArrayList<>();
		for (int i = 1; i <= 10; i++) {
			list.add(served("town", 1, "a" + i, "b" + i, 60.0 * i, 900.0, 600.0));
		}
		return list;
	}

	@Test
	public void waitIsTheNearestRankQuantileOfThePooledSample() {
		assertEquals(480.0, PooledDrtEstimator.quantile(new double[] { 60, 120, 180, 240, 300, 360, 420, 480, 540, 600 }, 0.75),
				1e-9);

		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		estimator.addIteration(1, tenWaits());

		// a pair that was never observed falls back to the origin group and period
		Estimate wait = estimator.wait("town", 1, "x", "y");
		assertEquals(480.0, wait.value(), 1e-9);
		assertEquals(10, wait.nObs());
		assertEquals(Level.GROUP_PERIOD, wait.level());
	}

	@Test
	public void theMeanCanBeUsedInsteadOfTheQuantile() {
		config.waitStatistic = "mean";
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		estimator.addIteration(1, tenWaits());
		assertEquals(330.0, estimator.wait("town", 1, "x", "y").value(), 1e-9);
	}

	@Test
	public void thereIsNoSmoothingOnTopOfThePooledEstimate() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		estimator.addIteration(1, tenWaits());
		assertEquals(480.0, estimator.wait("town", 1, "x", "y").value(), 1e-9);

		List<Observation> more = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			more.add(served("town", 1, "c" + i, "d" + i, 600.0, 900.0, 600.0));
		}
		estimator.addIteration(2, more);

		// exactly the quantile of the union (20 values, rank 15 = 600), not a blend of 480 and 600
		assertEquals(600.0, estimator.wait("town", 1, "x", "y").value(), 1e-9);
		assertEquals(20, estimator.wait("town", 1, "x", "y").nObs());
	}

	@Test
	public void onlyTheLastPoolIterationsAreKept() {
		config.poolIterations = 3;
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);

		// iteration 1 has huge waits, the iterations 2 to 4 small ones
		List<Observation> old = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			old.add(served("town", 1, "p", "q", 800.0, 900.0, 600.0));
		}
		estimator.addIteration(1, old);
		assertEquals(800.0, estimator.wait("town", 1, "x", "y").value(), 1e-9);

		for (int iteration = 2; iteration <= 4; iteration++) {
			List<Observation> small = new ArrayList<>();
			for (int i = 0; i < 4; i++) {
				small.add(served("town", 1, "p", "q", 100.0, 900.0, 600.0));
			}
			estimator.addIteration(iteration, small);
		}
		assertEquals(3, estimator.pooledIterations());
		assertEquals(12, estimator.pooledRequests());
		assertEquals("iteration 1 must have left the window", 100.0, estimator.wait("town", 1, "x", "y").value(), 1e-9);
	}

	@Test
	public void aPairIsUsedOnlyWithEnoughPooledObservations() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		List<Observation> list = new ArrayList<>(tenWaits());
		// pair (p, q) has 2 observations (minObs is 3), pair (r, s) has 3
		list.add(served("town", 1, "p", "q", 1000.0, 900.0, 600.0));
		list.add(served("town", 1, "p", "q", 1000.0, 900.0, 600.0));
		for (int i = 0; i < 3; i++) {
			list.add(served("town", 1, "r", "s", 30.0, 900.0, 600.0));
		}
		estimator.addIteration(1, list);

		Estimate two = estimator.wait("town", 1, "p", "q");
		assertEquals(Level.GROUP_PERIOD, two.level());

		Estimate three = estimator.wait("town", 1, "r", "s");
		assertEquals(Level.PAIR_PERIOD, three.level());
		assertEquals(3, three.nObs());
		assertEquals(30.0, three.value(), 1e-9);
	}

	@Test
	public void fallbackLevelsAreTriedInOrderAndEndAtThePrior() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		// nothing pooled: the prior of 5 minutes
		Estimate prior = estimator.wait("town", 1, "x", "y");
		assertEquals(Level.PRIOR, prior.level());
		assertEquals(300.0, prior.value(), 1e-9);
		assertEquals(0, prior.nObs());

		// data of town in period 1 only
		estimator.addIteration(1, tenWaits());
		assertEquals(Level.GROUP_PERIOD, estimator.wait("town", 1, "x", "y").level());
		// the same group in another period: the group over all periods
		assertEquals(Level.GROUP, estimator.wait("town", 3, "x", "y").level());
		// another group: all observations
		Estimate all = estimator.wait("corridor", 1, "x", "y");
		assertEquals(Level.ALL, all.level());
		assertEquals(480.0, all.value(), 1e-9);
	}

	@Test
	public void rejectionsAreCountedAsMaxWaitAndGiveTheRejectionRate() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		List<Observation> list = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			list.add(served("corridor", 2, "a", "b", 60.0, 900.0, 600.0));
		}
		for (int i = 0; i < 3; i++) {
			list.add(rejected("corridor", 2, "a", "b"));
		}
		estimator.addIteration(1, list);

		Estimate rate = estimator.rejection("corridor", 2, "x", "y");
		assertEquals(0.3, rate.value(), 1e-12);
		assertEquals(10, rate.nObs());

		// rejected requests count as 900 s: sorted 7 x 60, 3 x 900, rank 8 of 10 is 900
		assertEquals(900.0, estimator.wait("corridor", 2, "x", "y").value(), 1e-9);

		config.rejectedAsMaxWait = false;
		PooledDrtEstimator without = new PooledDrtEstimator(config, MAX_WAIT);
		without.addIteration(1, list);
		assertEquals(60.0, without.wait("corridor", 2, "x", "y").value(), 1e-9);
		assertEquals(0.3, without.rejection("corridor", 2, "x", "y").value(), 1e-12);
	}

	@Test
	public void rejectionRateHasNoDataPriorOfZero() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		Estimate prior = estimator.rejection("town", 0, "x", "y");
		assertEquals(0.0, prior.value(), 1e-12);
		assertEquals(Level.PRIOR, prior.level());
	}

	@Test
	public void rideTimeIsThePairFreeFlowTimeTimesThePooledRatio() {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		// no data: the detour factor of the prior
		assertEquals(1300.0, estimator.rideTime("town", 1, 1000.0), 1e-9);
		assertEquals(Level.PRIOR, estimator.rideRatio("town", 1).level());

		List<Observation> list = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			// ride is 1.5 times the free-flow time on pairs of different length
			list.add(served("town", 1, "a" + i, "b" + i, 100.0, 1.5 * 400.0 * (i + 1), 400.0 * (i + 1)));
		}
		estimator.addIteration(1, list);

		Estimate ratio = estimator.rideRatio("town", 1);
		assertEquals(1.5, ratio.value(), 1e-12);
		assertEquals(Level.GROUP_PERIOD, ratio.level());
		// applied to a pair that was never observed: its own free-flow time times the ratio
		assertEquals(3000.0, estimator.rideTime("town", 1, 2000.0), 1e-9);
	}

	@Test
	public void diagnosticsLogTheLevelsAndTheChangePerIteration() throws IOException {
		PooledDrtEstimator estimator = new PooledDrtEstimator(config, MAX_WAIT);
		List<String[]> pairs = List.of(new String[] { "a1", "b1" }, new String[] { "x", "y" }, new String[] { "u", "v" });

		estimator.addIteration(1, tenWaits());
		Diagnostics first = estimator.diagnostics(1, List.of("town", "corridor"), pairs);

		// 3 pairs x 2 groups x 4 periods = 24 queries, all of them are counted at some level
		assertEquals(24, first.waitLevels.values().stream().mapToInt(Integer::intValue).sum());
		assertEquals(24, first.rejectionLevels.values().stream().mapToInt(Integer::intValue).sum());
		// pair a1->b1 has only one observation (below minObs), so no query is answered at pair level
		assertEquals(0, (int) first.waitLevels.get(Level.PAIR_PERIOD));
		// town period 1 is answered by its group-period cell, for the 3 pairs
		assertEquals(3, (int) first.waitLevels.get(Level.GROUP_PERIOD));
		assertEquals(10, first.pooledRequests);
		assertTrue(Double.isNaN(first.meanAbsDeltaWait_s)); // nothing to compare with yet

		List<Observation> more = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			more.add(served("town", 1, "c" + i, "d" + i, 600.0, 900.0, 600.0));
		}
		estimator.addIteration(2, more);
		Diagnostics second = estimator.diagnostics(2, List.of("town", "corridor"), pairs);

		// every cell follows the same single group, so each moves from 480 s to 600 s
		assertEquals(120.0, second.meanAbsDeltaWait_s, 1e-9);
		assertEquals(0.0, second.meanAbsDeltaRejection, 1e-12);
		assertEquals(2, second.pooledIterations);

		Path file = folder.getRoot().toPath().resolve("drt_pseudo_convergence.csv");
		PooledDrtEstimator.appendConvergence(file, first);
		PooledDrtEstimator.appendConvergence(file, second);
		List<String> lines = Files.readAllLines(file);
		assertEquals(3, lines.size());
		assertTrue(lines.get(0).startsWith("iteration,"));
		assertTrue(lines.get(0).contains("wait_group_period"));
		assertTrue(lines.get(2).startsWith("2,2,20,"));

		Path cells = folder.getRoot().toPath().resolve("cells.csv");
		PooledDrtEstimator.writeCells(cells, second);
		assertEquals(1 + 2 * 4, Files.readAllLines(cells).size());
	}

	@Test
	public void oscillationIsDetectedOnlyForAlternatingSubstantialChanges() {
		assertTrue(PooledDrtEstimator.oscillates(List.of(300.0, 600.0, 300.0, 600.0, 300.0)));
		assertFalse("a trend is not an oscillation", PooledDrtEstimator.oscillates(List.of(300.0, 400.0, 500.0, 600.0, 700.0)));
		assertFalse("changes below 5% do not count",
				PooledDrtEstimator.oscillates(List.of(300.0, 301.0, 300.0, 301.0, 300.0)));
		assertFalse("not enough history", PooledDrtEstimator.oscillates(List.of(300.0, 600.0, 300.0)));
	}
}
