package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.nio.file.Path;

import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearchParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.DrtConfigs;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.run.DvrpConfigGroup;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;

/**
 * Adapts a configuration for DRT as part of PT (spec 4.2).
 *
 * <p>This is deliberately <em>not</em> {@code AdaptConfigForDrt}: that class makes
 * {@code drt} a mode-choice alternative, which this project forbids. Here only the
 * DVRP/DRT modules, the mobsim settings and the scoring parameters are set. The
 * discrete mode choice configuration is not touched.
 */
public class AdaptConfigForDrtPt {
	public static final double DEFAULT_MAX_WAIT_TIME = 900.0;
	public static final double DEFAULT_ALPHA = 1.5;
	public static final double DEFAULT_BETA = 600.0;
	public static final double DEFAULT_STOP_DURATION = 60.0;

	public static void adapt(Config config, String fleetPath, double maxWaitTime, double alpha, double beta,
			double stopDuration) {
		if (!config.getModules().containsKey(DvrpConfigGroup.GROUP_NAME)) {
			config.addModule(new DvrpConfigGroup());
		}

		MultiModeDrtConfigGroup multiMode = (MultiModeDrtConfigGroup) config.getModules()
				.get(MultiModeDrtConfigGroup.GROUP_NAME);
		if (multiMode == null) {
			multiMode = new MultiModeDrtConfigGroup();
			config.addModule(multiMode);
		}
		if (multiMode.getModalElements().stream().anyMatch(m -> DrtPtConfigGroup.DRT_MODE.equals(m.getMode()))) {
			throw new IllegalStateException("Configuration already has a drt mode");
		}

		DrtConfigGroup drt = new DrtConfigGroup();
		drt.setMode(DrtPtConfigGroup.DRT_MODE);
		drt.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
		drt.setStopDuration(stopDuration);
		drt.setVehiclesFile(fleetPath);
		drt.setDrtInsertionSearchParams(new ExtensiveInsertionSearchParams());

		DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) drt
				.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
		constraints.setMaxWaitTime(maxWaitTime);
		constraints.setMaxTravelTimeAlpha(alpha);
		constraints.setMaxTravelTimeBeta(beta);
		// Rejections are explicit and counted (spec 4.4).
		constraints.setRejectRequestIfMaxWaitOrTravelTimeViolated(true);

		multiMode.addParameterSet(drt);

		// MATSim throws if a leg mode has no scoring parameters (risk R5).
		for (String mode : new String[] { DrtPtConfigGroup.DRT_MODE, DrtPtConfigGroup.DRT_REJECTED_MODE }) {
			if (config.scoring().getModes().get(mode) == null) {
				config.scoring().addModeParams(new ScoringConfigGroup.ModeParams(mode));
			}
		}

		DrtConfigs.adjustMultiModeDrtConfig(multiMode, config.scoring(), config.routing());

		// DRT needs the QSim; DSim has no DVRP support.
		config.controller().setMobsim("qsim");

		// DVRP dynamic agents require the simulation to start from the very beginning.
		config.qsim().setStartTime(0.0);
		config.qsim().setSimStarttimeInterpretation(QSimConfigGroup.StarttimeInterpretation.onlyUseStarttime);

		ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).enabled = true;
	}

	public static void main(String[] args) throws CommandLine.ConfigurationException {
		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("input-config-path", "output-config-path", "fleet-path") //
				.allowOptions("schedule-path", "transit-vehicles-path", "max-wait-time", "max-travel-time-alpha",
						"max-travel-time-beta", "stop-duration", "stop-groups-path", "stop-facilities-path",
						"former-to-stop-path", "removed-transfer-times-path", "period-boundaries") //
				.build();

		Path output = Path.of(cmd.getOptionStrict("output-config-path")).toAbsolutePath();
		Path base = output.getParent();

		Config config = ConfigUtils.loadConfig(cmd.getOptionStrict("input-config-path"), new DrtPtConfigGroup());

		adapt(config, relative(base, cmd.getOptionStrict("fleet-path")),
				Double.parseDouble(cmd.getOption("max-wait-time").orElse(String.valueOf(DEFAULT_MAX_WAIT_TIME))),
				Double.parseDouble(cmd.getOption("max-travel-time-alpha").orElse(String.valueOf(DEFAULT_ALPHA))),
				Double.parseDouble(cmd.getOption("max-travel-time-beta").orElse(String.valueOf(DEFAULT_BETA))),
				Double.parseDouble(cmd.getOption("stop-duration").orElse(String.valueOf(DEFAULT_STOP_DURATION))));

		// Point the transit inputs at the prepared files (never at the baseline ones).
		if (cmd.hasOption("schedule-path")) {
			config.transit().setTransitScheduleFile(relative(base, cmd.getOptionStrict("schedule-path")));
		}
		if (cmd.hasOption("transit-vehicles-path")) {
			config.transit().setVehiclesFile(relative(base, cmd.getOptionStrict("transit-vehicles-path")));
		}
		if (cmd.hasOption("stop-groups-path")) {
			ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class).stopGroupsPath = relative(base,
					cmd.getOptionStrict("stop-groups-path"));
		}

		DrtPtConfigGroup drtPt = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		if (cmd.hasOption("stop-facilities-path")) {
			drtPt.stopFacilitiesPath = relative(base, cmd.getOptionStrict("stop-facilities-path"));
		}
		if (cmd.hasOption("former-to-stop-path")) {
			drtPt.formerToStopPath = relative(base, cmd.getOptionStrict("former-to-stop-path"));
		}
		if (cmd.hasOption("period-boundaries")) {
			drtPt.periodBoundaries = cmd.getOptionStrict("period-boundaries");
		}
		if (cmd.hasOption("removed-transfer-times-path")) {
			drtPt.removedTransferTimesPath = relative(base, cmd.getOptionStrict("removed-transfer-times-path"));
		}

		ConfigUtils.writeConfig(config, output.toString());
	}

	private static String relative(Path base, String path) {
		return base.relativize(Path.of(path).toAbsolutePath()).toString().replace('\\', '/');
	}
}
