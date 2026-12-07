package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;

public class TestAdaptConfigForDrtPt {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Config adapted() {
		Config config = ConfigUtils.createConfig(new DrtPtConfigGroup());
		AdaptConfigForDrtPt.adapt(config, "fleet.xml.gz", 900.0, 1.5, 600.0, 60.0);
		return config;
	}

	@Test
	public void setsSpecDrtParameters() {
		Config config = adapted();

		MultiModeDrtConfigGroup multiMode = (MultiModeDrtConfigGroup) config.getModules()
				.get(MultiModeDrtConfigGroup.GROUP_NAME);
		assertEquals(1, multiMode.getModalElements().size());

		DrtConfigGroup drt = multiMode.getModalElements().iterator().next();
		assertEquals("drt", drt.getMode());
		assertEquals(DrtConfigGroup.OperationalScheme.door2door, drt.getOperationalScheme());
		assertEquals(60.0, drt.getStopDuration(), 1e-9);
		assertEquals("fleet.xml.gz", drt.getVehiclesFile());

		DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) drt
				.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
		assertEquals(900.0, constraints.getMaxWaitTime(), 1e-9);
		assertEquals(1.5, constraints.getMaxTravelTimeAlpha(), 1e-9);
		assertEquals(600.0, constraints.getMaxTravelTimeBeta(), 1e-9);
		assertTrue(constraints.isRejectRequestIfMaxWaitOrTravelTimeViolated());
	}

	@Test
	public void scoringHasBothModesAndMobsimIsQsim() {
		Config config = adapted();
		// risk R5: MATSim throws for a leg mode without scoring parameters
		assertNotNull(config.scoring().getModes().get("drt"));
		assertNotNull(config.scoring().getModes().get("drt_rejected"));
		assertEquals("qsim", config.controller().getMobsim());
		// DVRP dynamic agents refuse to run otherwise
		assertEquals(org.matsim.core.config.groups.QSimConfigGroup.StarttimeInterpretation.onlyUseStarttime,
				config.qsim().getSimStarttimeInterpretation());
		assertEquals(0.0, config.qsim().getStartTime().seconds(), 1e-9);
		assertTrue(ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).enabled);
	}

	@Test
	public void doesNotMakeDrtAModeChoiceAlternative() {
		Config config = adapted();
		// The discrete mode choice module must not even be created by the adapter.
		assertFalse(config.getModules().containsKey("DiscreteModeChoice"));
	}

	@Test(expected = IllegalStateException.class)
	public void refusesToAdaptTwice() {
		Config config = adapted();
		AdaptConfigForDrtPt.adapt(config, "fleet.xml.gz", 900.0, 1.5, 600.0, 60.0);
	}

	@Test
	public void configGroupSurvivesWriteAndRead() throws IOException {
		Config config = adapted();
		DrtPtConfigGroup group = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		group.poolIterations = 7;
		group.waitQuantile = 0.9;
		group.drtConstant = -0.3;

		File file = folder.newFile("config.xml");
		ConfigUtils.writeConfig(config, file.getAbsolutePath());

		Config read = ConfigUtils.loadConfig(file.getAbsolutePath(), new DrtPtConfigGroup());
		DrtPtConfigGroup readGroup = ConfigUtils.addOrGetModule(read, DrtPtConfigGroup.class);
		assertEquals(7, readGroup.poolIterations);
		assertEquals(0.9, readGroup.waitQuantile, 1e-12);
		assertEquals(-0.3, readGroup.drtConstant, 1e-12);
		assertTrue(readGroup.enabled);
	}

	@Test
	public void distanceClassesUseTheConfiguredBoundaries() {
		DrtPtConfigGroup group = new DrtPtConfigGroup();
		assertEquals(0, group.distanceClass(100.0));
		assertEquals(1, group.distanceClass(1500.0));
		assertEquals(1, group.distanceClass(3999.0));
		assertEquals(2, group.distanceClass(4000.0));
		group.distanceClassBoundaries = "";
		assertEquals(0, group.distanceClass(50000.0));
	}

	@Test(expected = IllegalArgumentException.class)
	public void poolIterationsMustBePositive() {
		Config config = ConfigUtils.createConfig(new DrtPtConfigGroup());
		ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).poolIterations = 0;
		ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).checkConsistency(config);
	}

	@Test(expected = IllegalArgumentException.class)
	public void periodBoundariesMustAscend() {
		Config config = ConfigUtils.createConfig(new DrtPtConfigGroup());
		ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).periodBoundaries = "40000,30000";
		ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).checkConsistency(config);
	}

	@Test
	public void periodsFollowTheBoundaries() {
		DrtPtConfigGroup group = new DrtPtConfigGroup();
		group.periodBoundaries = "30600,45000,59400";
		assertEquals(4, group.periodCount());
		assertEquals(0, group.period(21600.0));
		assertEquals(1, group.period(30600.0));
		assertEquals(2, group.period(50000.0));
		assertEquals(3, group.period(70000.0));
	}
}
