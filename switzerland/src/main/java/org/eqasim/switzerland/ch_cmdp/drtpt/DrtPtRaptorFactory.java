package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.Config;
import org.matsim.core.api.experimental.events.EventsManager;

import com.google.inject.Inject;
import com.google.inject.Provider;

import ch.sbb.matsim.routing.pt.raptor.OccupancyData;
import ch.sbb.matsim.routing.pt.raptor.RaptorInVehicleCostCalculator;
import ch.sbb.matsim.routing.pt.raptor.RaptorParametersForPerson;
import ch.sbb.matsim.routing.pt.raptor.RaptorRouteSelector;
import ch.sbb.matsim.routing.pt.raptor.RaptorStopFinder;
import ch.sbb.matsim.routing.pt.raptor.RaptorTransferCostCalculator;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptor;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorFactory;

/**
 * The SwissRailRaptor factory of S1: the router is built from the data of {@link DrtPtRoutingData} (base schedule plus
 * synthetic lines) instead of from the schedule of the mobsim, which is never changed.
 */
public class DrtPtRaptorFactory extends SwissRailRaptorFactory {
	private final DrtPtRoutingData routingData;
	private final RaptorParametersForPerson parametersForPerson;
	private final RaptorRouteSelector routeSelector;
	private final Provider<RaptorStopFinder> stopFinderProvider;
	private final RaptorInVehicleCostCalculator inVehicleCostCalculator;
	private final RaptorTransferCostCalculator transferCostCalculator;

	@Inject
	public DrtPtRaptorFactory(Scenario scenario, Config config, RaptorParametersForPerson parametersForPerson,
			RaptorRouteSelector routeSelector, Provider<RaptorStopFinder> stopFinderProvider, OccupancyData occupancyData,
			RaptorInVehicleCostCalculator inVehicleCostCalculator, RaptorTransferCostCalculator transferCostCalculator,
			EventsManager events, DrtPtRoutingData routingData) {
		super(scenario, config, parametersForPerson, routeSelector, stopFinderProvider, occupancyData,
				inVehicleCostCalculator, transferCostCalculator, events);
		this.routingData = routingData;
		this.parametersForPerson = parametersForPerson;
		this.routeSelector = routeSelector;
		this.stopFinderProvider = stopFinderProvider;
		this.inVehicleCostCalculator = inVehicleCostCalculator;
		this.transferCostCalculator = transferCostCalculator;
	}

	@Override
	public SwissRailRaptor get() {
		return new SwissRailRaptor(routingData.snapshot().data(), parametersForPerson, routeSelector,
				stopFinderProvider.get(), inVehicleCostCalculator, transferCostCalculator);
	}
}
