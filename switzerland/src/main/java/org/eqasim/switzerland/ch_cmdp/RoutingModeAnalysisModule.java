package org.eqasim.switzerland.ch_cmdp;

import org.matsim.core.controler.AbstractModule;
import org.matsim.core.router.AnalysisMainModeIdentifier;
import org.matsim.core.router.RoutingModeMainModeIdentifier;

/**
 * Labels trips in the analysis outputs (output_trips.csv, modestats, ...) by their routing mode, the mode the mode
 * choice chose. Without it MATSim's DefaultAnalysisMainModeIdentifier ranks the leg modes of a trip by a fixed
 * hierarchy, which labels a DRT-only pt trip as drt and some walk trips differently from their routing mode.
 * Installed in every ch_cmdp run, with or without DRT, so that S0 and S1 are labelled the same way.
 */
public class RoutingModeAnalysisModule extends AbstractModule {
	@Override
	public void install() {
		bind(AnalysisMainModeIdentifier.class).to(RoutingModeMainModeIdentifier.class);
	}
}
