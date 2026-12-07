package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.Map;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.dvrp.passenger.DefaultPassengerEngine;
import org.matsim.contrib.dvrp.passenger.PassengerEngine;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.contrib.dvrp.run.DvrpMode;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.modal.ModalProviders;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.mobsim.qsim.DefaultTeleportationEngine;

import com.google.inject.Inject;
import com.google.inject.Key;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.google.inject.name.Names;

/**
 * QSim module of the DRT-in-PT extension: installs {@link RejectionFallbackPassengerEngine} as the passenger engine of
 * the {@code drt} mode, around the default DVRP engine. Registered as an overriding QSim module, after the DRT module.
 */
public class DrtPtQSimModule extends AbstractDvrpModeQSimModule {
	private static final String DEFAULT_ENGINE = "drtpt-default-passenger-engine";

	public DrtPtQSimModule() {
		super(DrtPtConfigGroup.DRT_MODE);
	}

	@Override
	protected void configureQSim() {
		// the default engine, under its own key: it is the delegate of the decorator
		bind(Key.get(PassengerEngine.class, Names.named(DEFAULT_ENGINE)))
				.toProvider(DefaultPassengerEngine.createProvider(getMode())).in(Singleton.class);

		bindModal(PassengerEngine.class).toProvider(new ModalProviders.AbstractProvider<DvrpMode, PassengerEngine>(getMode(),
				DvrpModes::mode) {
			@Inject
			@Named(DEFAULT_ENGINE)
			PassengerEngine delegate;
			@Inject
			EventsManager events;
			@Inject
			Scenario scenario;
			@Inject
			Config config;
			@Inject
			DrtRejectionStats stats;
			@Inject
			DrtPtRoutingData routingData;

			@Override
			public PassengerEngine get() {
				Map<Id<Link>, String> groups = routingData.groupsByLink();
				return new RejectionFallbackPassengerEngine(getMode(), delegate,
						new DefaultTeleportationEngine(scenario, events, false),
						ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class), stats,
						link -> groups.getOrDefault(link, DrtStopGroups.OUTSIDE));
			}
		}).in(Singleton.class);
	}
}
