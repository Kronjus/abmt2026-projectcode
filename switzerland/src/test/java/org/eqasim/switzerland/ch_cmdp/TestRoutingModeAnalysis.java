package org.eqasim.switzerland.ch_cmdp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtConfigGroup;
import org.junit.Test;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Injector;
import org.matsim.core.router.AnalysisMainModeIdentifier;
import org.matsim.core.router.RoutingModeMainModeIdentifier;

/**
 * Every ch_cmdp run (S0a, S0b and S1) labels trips in the analysis outputs (output_trips.csv, modestats) by their
 * routing mode, so that the scenarios are labelled the same way.
 */
public class TestRoutingModeAnalysis {
	private static boolean registered(Config config) throws Exception {
		return new SwitzerlandConfigurator(new CommandLine.Builder(new String[0]).build()).getModules(config).stream()
				.anyMatch(m -> m instanceof RoutingModeAnalysisModule);
	}

	@Test
	public void activeWithoutDrtPt() throws Exception {
		assertTrue(registered(ConfigUtils.createConfig()));
	}

	@Test
	public void activeWithDrtPt() throws Exception {
		assertTrue(registered(ConfigUtils.createConfig(new DrtPtConfigGroup())));
	}

	@Test
	public void bindsTheRoutingModeIdentifier() {
		var injector = Injector.createInjector(ConfigUtils.createConfig(), new RoutingModeAnalysisModule());
		assertEquals(RoutingModeMainModeIdentifier.class,
				injector.getInstance(AnalysisMainModeIdentifier.class).getClass());
	}
}
