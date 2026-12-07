package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.router.DefaultMainLegRouter.RouteCreator;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.core.router.AnalysisMainModeIdentifier;
import org.matsim.core.router.MainModeIdentifier;
import org.matsim.core.router.RoutingModeMainModeIdentifier;
import org.matsim.core.router.RoutingModule;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.google.inject.Key;
import com.google.inject.Provider;
import com.google.inject.Provides;
import com.google.inject.Singleton;

import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorFactory;
import ch.sbb.matsim.routing.pt.raptor.SwissRailRaptorRoutingModuleProvider;

/**
 * Guice module of the DRT-in-PT extension. Active only when the config has a {@code drtPt} module (see
 * {@code SwitzerlandConfigurator}), so S0 is not affected.
 *
 * <ul>
 * <li>Routing: SwissRailRaptor is built from the routing copy of the schedule (base plus synthetic lines), at the start of
 * every iteration, and the routing module bound for {@code pt} rewrites the legs on synthetic routes to {@code drt} legs.
 * The mobsim only gets the {@code drt} legs and the real schedule.</li>
 * <li>Main mode: the DRT module of MATSim binds its own {@code MainModeIdentifier}, which would identify a trip made of
 * {@code drt} legs as a {@code drt} trip. Here the routing-mode identifier is bound again, so that such a trip stays a
 * {@code pt} trip (risk R4). The same identifier is bound for the analysis outputs ({@code output_trips.csv},
 * {@code modestats}).</li>
 * <li>Feedback (step 7): the DRT requests of an iteration feed the {@link PooledDrtEstimator}; the routing copy and the
 * expectations of the next iteration come from its estimates ({@link DrtFeedbackListener}).</li>
 * <li>Diagnostics: the utilisation of the fleet and the rebuild of the routing data are written per iteration.</li>
 * </ul>
 */
public class DrtPtModule extends AbstractModule {
	@Override
	public void install() {
		// The DRT module (registered before this one) binds MultiModeDrtMainModeIdentifier. Later modules win.
		bind(MainModeIdentifier.class).to(RoutingModeMainModeIdentifier.class);
		// The analysis outputs (output_trips.csv, modestats) use MATSim's DefaultAnalysisMainModeIdentifier otherwise, whose
		// mode hierarchy labels a DRT-only trip (walk-drt-walk) as drt. Label trips by their routing mode there as well.
		// SwitzerlandConfigurator binds the same for every run (RoutingModeAnalysisModule); this module repeats it so that
		// it is complete on its own (the toy scenario installs it without the configurator).
		bind(AnalysisMainModeIdentifier.class).to(RoutingModeMainModeIdentifier.class);

		bind(DrtPtRoutingData.class).asEagerSingleton();
		bind(DrtPtExpectations.class).in(Singleton.class);
		bind(DrtExpectations.class).to(DrtPtExpectations.class);
		bind(SwissRailRaptorFactory.class).to(DrtPtRaptorFactory.class);
		// MATSim requires explicit bindings; the provider is created here to wrap the module that it builds
		bind(SwissRailRaptorRoutingModuleProvider.class);
		addRoutingModuleBinding("pt").toProvider(PtRoutingModuleProvider.class);

		// feedback loop (step 7): the DRT requests of an iteration feed the estimator, and the routing copy and the
		// expectations of the next iteration are built from it, at the iteration start
		addEventHandlerBinding().to(DrtObservationCollector.class);
		addControlerListenerBinding().to(DrtFeedbackListener.class);

		// before the first mobsim: trips on the removed lines are routed again over the routing copy
		bind(DrtPtStartupReroute.Worker.class);
		bind(DrtPtStartupReroute.Result.class).in(Singleton.class);
		addPersonPrepareForSimAlgorithm().to(DrtPtStartupReroute.Preparation.class);

		bind(DrtRejectionStats.class).in(Singleton.class);
		addControlerListenerBinding().to(DrtRejectionListener.class);

		bind(DrtUtilisationHandler.class).in(Singleton.class);
		addEventHandlerBinding().to(DrtUtilisationHandler.class);
		addControlerListenerBinding().to(DrtUtilisationListener.class);
	}

	/** The routing module of {@code pt}: SwissRailRaptor over the routing copy, with the leg rewrite on top. */
	static class PtRoutingModuleProvider implements Provider<RoutingModule> {
		@Inject
		Injector injector;
		@Inject
		DrtPtRoutingData routingData;
		@Inject
		Scenario scenario;

		@Override
		public RoutingModule get() {
			// built with DrtPtRaptorFactory, so it routes over the routing copy
			RoutingModule raptor = injector.getInstance(SwissRailRaptorRoutingModuleProvider.class).get();
			RouteCreator creator = injector.getInstance(Key.get(RouteCreator.class, DvrpModes.mode(DrtPtConfigGroup.DRT_MODE)));

			// DVRP routes on its own filtered copy of the network, with its own node objects: the links handed to the
			// route creator must come from that network, as in the DRT module itself
			Network drtNetwork = injector.getInstance(Key.get(Network.class, DvrpModes.mode(DrtPtConfigGroup.DRT_MODE)));

			return new DrtLegRewriter(raptor, routingData.stops(), drtNetwork, creator,
					scenario.getPopulation().getFactory().getRouteFactories(),
					(from, to) -> routingData.freeFlow().between(from, to).distance_m());
		}
	}

	/** The observations of the DRT requests of an iteration, for the feedback loop. */
	@Provides
	@Singleton
	DrtObservationCollector provideObservationCollector(DrtPtRoutingData routingData, Config config) {
		return new DrtObservationCollector(DrtPtConfigGroup.DRT_MODE,
				ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class), routingData.stopIdsByLink(),
				routingData.groupsByLink(), (from, to) -> routingData.freeFlow().between(from, to).time_s());
	}

	/** Writes {@code drt_rejections.csv} (the rejections of every iteration) and starts the next iteration with zero. */
	@Singleton
	static class DrtRejectionListener implements IterationEndsListener {
		private final DrtRejectionStats stats;
		private final OutputDirectoryHierarchy output;

		@Inject
		DrtRejectionListener(DrtRejectionStats stats, OutputDirectoryHierarchy output) {
			this.stats = stats;
			this.output = output;
		}

		@Override
		public void notifyIterationEnds(IterationEndsEvent event) {
			try {
				stats.append(Path.of(output.getOutputFilename("drt_rejections.csv")), event.getIteration());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			LoggerHolder.LOG.info("DRT rejections, iteration {}: {} of {} requests", event.getIteration(),
					stats.totalRejections(), stats.totalRequests());
			stats.reset();
		}
	}

	private static final class LoggerHolder {
		static final Logger LOG = LogManager.getLogger(DrtRejectionListener.class);
	}

	/** Writes {@code drt_utilisation.csv} (one row per iteration) into the output directory. */
	@Singleton
	static class DrtUtilisationListener implements IterationEndsListener {
		private static final Logger LOG = LogManager.getLogger(DrtUtilisationListener.class);

		private final DrtUtilisationHandler handler;
		private final OutputDirectoryHierarchy output;
		private final DrtFleetInfo fleet;

		@Inject
		DrtUtilisationListener(DrtUtilisationHandler handler, OutputDirectoryHierarchy output, DrtPtRoutingData routingData) {
			this.handler = handler;
			this.output = output;
			this.fleet = routingData.fleet();
		}

		@Override
		public void notifyIterationEnds(IterationEndsEvent event) {
			DrtUtilisationHandler.Utilisation u = handler.summarize(fleet.vehicles(), fleet.serviceSeconds(),
					fleet.serviceEnd());
			try {
				DrtUtilisationHandler.appendRow(Path.of(output.getOutputFilename("drt_utilisation.csv")),
						event.getIteration(), u);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			LOG.info("DRT utilisation, iteration {}: {} requests ({} rejected), idle share {}, vehicle utilisation {}",
					event.getIteration(), u.requests(), u.rejected(), String.format("%.3f", u.idleShare()),
					String.format("%.3f", u.vehicleUtilisation()));
		}
	}
}
