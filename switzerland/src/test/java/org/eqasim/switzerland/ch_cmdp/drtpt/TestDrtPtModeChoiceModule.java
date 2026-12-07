package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertTrue;

import org.eqasim.core.simulation.mode_choice.cost.CostModel;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.junit.Test;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;

import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Injector;

import com.google.inject.name.Names;

/** The injector hands the DRT-aware predictor to everything that asks for the PtPredictor. */
public class TestDrtPtModeChoiceModule {
	@Test
	public void ptPredictorResolvesToTheDrtAwareOne() {
		Config config = ConfigUtils.createConfig(new DrtPtConfigGroup());
		com.google.inject.Injector injector = Injector.createInjector(config, new DrtPtModeChoiceModule(), new AbstractModule() {
			@Override
			public void install() {
				bind(CostModel.class).annotatedWith(Names.named("pt")).toInstance((p, t, e) -> 0.0);
				bind(DrtExpectations.class).toInstance(new DrtExpectations() {
					public double wait_s(org.matsim.api.core.v01.population.Leg l) { return 0; }
					public double rideTime_s(org.matsim.api.core.v01.population.Leg l) { return 0; }
					public double rejection(org.matsim.api.core.v01.population.Leg l) { return 0; }
					public double rejectionFallbackTime_s(org.matsim.api.core.v01.population.Leg l) { return 0; }
				});
			}
		});
		assertTrue(injector.getInstance(PtPredictor.class) instanceof SwissDrtPtPredictor);
	}
}
