package org.eqasim.switzerland.ch_cmdp;

import org.eqasim.core.components.config.EqasimConfigGroup;
import org.eqasim.core.simulation.EqasimConfigurator;
import org.eqasim.switzerland.ch_cmdp.config.SwissPTZonesConfigGroup;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtConfigGroup;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtModeChoiceModule;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtModule;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtQSimModule;
import org.eqasim.switzerland.ch_cmdp.mode_choice.SwissModeChoiceModule;
import org.eqasim.switzerland.ch_cmdp.routing.pt_cache.PtRouteCacheConfigGroup;
import org.eqasim.switzerland.ch_cmdp.walk.WalkConfigGroup;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.Config;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.config.groups.RoutingConfigGroup;
import org.matsim.core.config.groups.TravelTimeCalculatorConfigGroup;
import org.matsim.households.Household;
import org.matsim.vehicles.VehicleType;

import java.util.*;

public class SwitzerlandConfigurator extends EqasimConfigurator {
	private CommandLine cmd;
	public SwitzerlandConfigurator(CommandLine cmd) {
		super(cmd);
		this.cmd = cmd;

		registerConfigGroup(new SwissPTZonesConfigGroup(), true);
		registerConfigGroup(new PtRouteCacheConfigGroup(), true);
		registerConfigGroup(new WalkConfigGroup(), true);
		// Optional: only active when the config has a drtPt module, so S0 is unaffected.
		registerConfigGroup(new DrtPtConfigGroup(), true);
		registerModule(new SwissModeChoiceModule(cmd));
		// All runs, S0 included: trips are labelled by their routing mode in the analysis outputs.
		registerModule(new RoutingModeAnalysisModule());
		// Registered last: later modules win, and these override the DRT module's main mode identifier and the pt predictor.
		registerModule(new DrtPtModule(), DrtPtConfigGroup.GROUP_NAME);
		registerModule(new DrtPtModeChoiceModule(), DrtPtConfigGroup.GROUP_NAME);
		registerQSimModule(new DrtPtQSimModule(), DrtPtConfigGroup.GROUP_NAME);
	}

	@Override
	public void adjustScenario(Scenario scenario) {
		// Only copy inputs consumed by this runner. Person municipalityType and
		// bikeAvailability are unused (activity municipalityType and bikeAvail are used).
		for (Household household : scenario.getHouseholds().getHouseholds().values()) {
			var members = household.getMemberIds().stream()
					.map(id -> scenario.getPopulation().getPersons().get(id))
					.filter(Objects::nonNull).toList();
			for (Person person : members) {
				for (String attribute : List.of("spRegion", "numberOfCars", "cantonId",
						"incomePerCapita", "cantonName", "ovgk")) {
					copyRequiredAttribute(household, person, attribute);
				}
			}
			if (members.stream().anyMatch(p -> p.getAttributes().getAttribute("carOwnershipRatio") == null)) {
				long adults = members.stream()
						.filter(p -> ((Number) p.getAttributes().getAttribute("age")).intValue() >= 18).count();
				for (Person person : members) {
					if (person.getAttributes().getAttribute("carOwnershipRatio") == null) {
						double cars = Double.parseDouble(person.getAttributes()
								.getAttribute("numberOfCars").toString().replace("+", ""));
						double ratio = adults > 0 ? 1.0 - cars / adults : 0.0;
						person.getAttributes().putAttribute("carOwnershipRatio", Math.min(Math.max(0.0, ratio), 1.0));
					}
				}
			}
		}
	}

	private static void copyRequiredAttribute(Household household, Person person, String attribute) {
		if (person.getAttributes().getAttribute(attribute) != null) return;
		Object value = household.getAttributes().getAttribute(attribute);
		if (value == null) {
			throw new IllegalArgumentException("Missing required attribute '" + attribute
					+ "' on person " + person.getId() + " and household " + household.getId());
		}
		person.getAttributes().putAttribute(attribute, value);
	}
	
	public void adjustPTpcu(Scenario scenario) {
		
		if (cmd.getOption("samplingRateForPT").isPresent()) {
			
			double samplingRate = Double.parseDouble(cmd.getOption("samplingRateForPT").get());
			
			for (VehicleType vt : scenario.getTransitVehicles().getVehicleTypes().values()) {
				
				vt.setPcuEquivalents(vt.getPcuEquivalents() * samplingRate);
			}
			
		}
	}

	public void configure(Config config) {
		//EqasimConfigGroup eqasimConfig = EqasimConfigGroup.get(config);

		config.qsim().setNumberOfThreads(Math.min(12, Runtime.getRuntime().availableProcessors()));
		config.global().setNumberOfThreads(Runtime.getRuntime().availableProcessors());

	}

	/** Relative tolerance of the sample size rule below (1%). */
	public static final double SAMPLE_SIZE_RULE_TOLERANCE = 0.01;

	/**
	 * The capacity factors of a sample follow a deliberate rule: the flow capacity factor equals the sample
	 * size and the storage capacity factor equals {@code sampleSize^0.75} (for a 10% sample 0.1 and 0.1778).
	 *
	 * <p>MATSim 2026.0 itself insists that storage and flow factors are equal within
	 * {@code global.relativeToleranceForSampleSizeFactors}, which defaults to 0 and has no config or command
	 * line parameter, only a public setter. This method (1) enforces our rule, failing with a clear message
	 * if it is violated, and (2) sets MATSim's tolerance to exactly what the configured factors need, so
	 * MATSim's own check stays active with the smallest allowance that admits our rule.
	 *
	 * <p>Call after the command line options were applied to the config, so that overrides cannot bypass it.
	 */
	public static void applySampleSizeRule(Config config) {
		double sampleSize = EqasimConfigGroup.get(config).getSampleSize();
		double flow = config.qsim().getFlowCapFactor();
		double storage = config.qsim().getStorageCapFactor();
		double expectedStorage = Math.pow(sampleSize, 0.75);

		if (Math.abs(flow - sampleSize) > SAMPLE_SIZE_RULE_TOLERANCE * sampleSize) {
			throw new IllegalArgumentException(String.format(
					"qsim.flowCapacityFactor=%s must equal the sample size %s (eqasim.sampleSize) within %.0f%%", flow,
					sampleSize, 100.0 * SAMPLE_SIZE_RULE_TOLERANCE));
		}
		if (Math.abs(storage - expectedStorage) > SAMPLE_SIZE_RULE_TOLERANCE * expectedStorage) {
			throw new IllegalArgumentException(String.format(
					"qsim.storageCapacityFactor=%s must equal sampleSize^0.75 = %s (sample size %s) within %.0f%%",
					storage, expectedStorage, sampleSize, 100.0 * SAMPLE_SIZE_RULE_TOLERANCE));
		}

		double needed = Math.abs(storage - flow) / flow;
		String countsFile = config.counts().getCountsFileName();
		if (countsFile != null && !countsFile.isEmpty()) {
			needed = Math.max(needed, Math.abs(config.counts().getCountsScaleFactor() - flow) / flow);
		}
		config.global().setRelativeToleranceForSampleSizeFactors(needed * 1.001 + 1e-9);
	}

	public void removeBikeFromRoutedModes(Config config) {
		QSimConfigGroup qsimConfigGroup = config.qsim();
		Set<String> mainModes = new HashSet<>(qsimConfigGroup.getMainModes());
		// if bike is routed, we should turn this off
		if (mainModes.contains(TransportMode.bike)) {
			// remove it from qsim
			mainModes.remove(TransportMode.bike);
			qsimConfigGroup.setMainModes(mainModes);

			// remove it from the router
			RoutingConfigGroup routingConfig  = config.routing();
			List<String> routedModes = new ArrayList<>(routingConfig.getNetworkModes());
			if (routedModes.contains(TransportMode.bike)) {
				routedModes.remove(TransportMode.bike);
				routingConfig.setNetworkModes(routedModes);
			}

			// change link dynamics to FIFO
			qsimConfigGroup.setLinkDynamics(QSimConfigGroup.LinkDynamics.FIFO);

			// remove from tt calculator
			TravelTimeCalculatorConfigGroup ttcConfig = config.travelTimeCalculator();
            ttcConfig.getAnalyzedModes().remove(TransportMode.bike);

			// set the beeline factor and speed for bike mode
			RoutingConfigGroup.TeleportedModeParams bikeParams = routingConfig.getOrCreateModeRoutingParams(TransportMode.bike);
			bikeParams.setBeelineDistanceFactor(1.4);
			bikeParams.setTeleportedModeSpeed(4.0);
		}

	}
}
