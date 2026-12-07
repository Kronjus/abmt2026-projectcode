package org.eqasim.switzerland.ch_cmdp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.eqasim.core.components.config.EqasimConfigGroup;
import org.junit.Test;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;

/** The capacity factors of a sample follow sampleSize^0.75, identical in S0 and S1. */
public class TestSampleSizeRule {
	private Config config(double sampleSize, double flow, double storage) {
		Config config = ConfigUtils.createConfig(new EqasimConfigGroup());
		EqasimConfigGroup.get(config).setSampleSize(sampleSize);
		config.qsim().setFlowCapFactor(flow);
		config.qsim().setStorageCapFactor(storage);
		return config;
	}

	@Test
	public void tenPercentSampleWithTheStandardRuleIsAccepted() {
		Config config = config(0.1, 0.1, 0.1778279410038923);

		// without the rule MATSim 2026.0 rejects exactly this combination
		assertThrows(RuntimeException.class, config::checkConsistency);

		SwitzerlandConfigurator.applySampleSizeRule(config);
		config.checkConsistency(); // MATSim's own check stays active and now passes
		assertEquals(0.1778279410038923, config.qsim().getStorageCapFactor(), 1e-12);
	}

	@Test
	public void fullSampleIsAccepted() {
		Config config = config(1.0, 1.0, 1.0);
		SwitzerlandConfigurator.applySampleSizeRule(config);
		config.checkConsistency();
	}

	@Test
	public void storageEqualToFlowViolatesTheRule() {
		// the value was rejected on purpose: it would change the model
		Config config = config(0.1, 0.1, 0.1);
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> SwitzerlandConfigurator.applySampleSizeRule(config));
		assertEquals(true, e.getMessage().contains("sampleSize^0.75"));
	}

	@Test
	public void anyOtherStorageFactorViolatesTheRule() {
		assertThrows(IllegalArgumentException.class,
				() -> SwitzerlandConfigurator.applySampleSizeRule(config(0.1, 0.1, 0.2)));
	}

	@Test
	public void flowFactorMustEqualTheSampleSize() {
		assertThrows(IllegalArgumentException.class,
				() -> SwitzerlandConfigurator.applySampleSizeRule(config(0.1, 0.2, 0.1778279410038923)));
	}

	@Test
	public void theRuleAllowsASmallRoundingDifference() {
		SwitzerlandConfigurator.applySampleSizeRule(config(0.1, 0.1, 0.1778));
	}
}
