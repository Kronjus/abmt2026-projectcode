package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.matsim.core.controler.AbstractModule;

/**
 * Mode choice part of the DRT-in-PT extension: a pt alternative may contain {@code drt} legs, which the predictor of the
 * core cannot handle. Active together with {@link DrtPtModule} (the {@code drtPt} config module), but a separate module
 * because it needs the mode choice set-up (the {@code pt} cost model), which a plain DRT simulation does not have.
 */
public class DrtPtModeChoiceModule extends AbstractModule {
	@Override
	public void install() {
		bind(PtPredictor.class).to(SwissDrtPtPredictor.class);
	}
}
