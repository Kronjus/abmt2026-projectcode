package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.PersonPrepareForSimAlgorithm;
import org.matsim.core.population.algorithms.ParallelPersonAlgorithmUtils;
import org.matsim.core.router.PlanRouter;
import org.matsim.core.router.TripRouter;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.timing.TimeInterpretation;
import org.matsim.core.utils.timing.TimeTracker;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;

import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.Singleton;

/**
 * Start-up reroute (spec step 3c). The population file still has PT legs on the removed lines (533 and 540), which no longer
 * exist in the mobsim schedule: the simulation would fail on them. Before the first mobsim exactly the trips whose plans
 * reference a transit line or route that is not in the mobsim schedule are routed again, with the routing module bound for
 * {@code pt}, which runs over the routing copy with the prior pseudo-schedule and so may produce {@code drt} legs. All
 * other trips, and all other plans, are left as they are. The population file is not edited.
 */
public final class DrtPtStartupReroute {
	private static final Logger LOG = LogManager.getLogger(DrtPtStartupReroute.class);

	private DrtPtStartupReroute() {
	}

	/** True if a leg of the trip uses a transit line or route that the mobsim schedule does not have. */
	public static boolean referencesRemovedRoute(TripStructureUtils.Trip trip, Scenario scenario) {
		for (Leg leg : trip.getLegsOnly()) {
			if (leg.getRoute() instanceof TransitPassengerRoute route) {
				TransitPassengerRoute current = route;
				while (current != null) { // chained routes of the same trip
					TransitLine line = scenario.getTransitSchedule().getTransitLines().get(current.getLineId());
					if (line == null) {
						return true;
					}
					TransitRoute transitRoute = line.getRoutes().get(current.getRouteId());
					if (transitRoute == null) {
						return true;
					}
					current = current.getChainedRoute();
				}
			}
		}
		return false;
	}

	/** What the reroute did, for the log, the output file and the tests. */
	public record Report(long plansChecked, long tripsRerouted, long tripsWithDrt, long tripsWithoutDrt) {
	}

	/** Counts and writes the result of the reroute. */
	@Singleton
	public static final class Result {
		private volatile Report report = new Report(0, 0, 0, 0);

		public Report report() {
			return report;
		}

		void set(Report report) {
			this.report = report;
		}
	}

	public static Report run(Scenario scenario, int threads, Provider<Worker> workers) {
		LongAdder plans = new LongAdder();
		LongAdder rerouted = new LongAdder();
		LongAdder withDrt = new LongAdder();
		ParallelPersonAlgorithmUtils.run(scenario.getPopulation(), threads,
				(ParallelPersonAlgorithmUtils.PersonAlgorithmProvider) () -> {
					Worker worker;
					synchronized (workers) {
						worker = workers.get();
					}
					return person -> person.getPlans().forEach(plan -> {
						plans.increment();
						long[] counts = worker.run(plan);
						rerouted.add(counts[0]);
						withDrt.add(counts[1]);
					});
				});
		return new Report(plans.sum(), rerouted.sum(), withDrt.sum(), rerouted.sum() - withDrt.sum());
	}

	public static final class Worker {
		private final Scenario scenario;
		private final TripRouter router;
		private final TimeInterpretation time;

		@Inject
		public Worker(Scenario scenario, TripRouter router, TimeInterpretation time) {
			this.scenario = scenario;
			this.router = router;
			this.time = time;
		}

		/** @return {trips rerouted, of which now contain a drt leg} */
		long[] run(Plan plan) {
			TimeTracker tracker = new TimeTracker(time);
			long rerouted = 0;
			long withDrt = 0;
			for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(plan)) {
				tracker.addActivity(trip.getOriginActivity());
				List<? extends PlanElement> elements = trip.getTripElements();
				if (referencesRemovedRoute(trip, scenario)) {
					if (!tracker.getTime().isDefined()) {
						throw new IllegalStateException("Undefined departure time for " + plan.getPerson().getId());
					}
					String mode = TripStructureUtils.getRoutingMode(trip.getLegsOnly().get(0));
					if (mode == null) {
						mode = TripStructureUtils.identifyMainMode(elements);
					}
					elements = router.calcRoute(mode,
							FacilitiesUtils.toFacility(trip.getOriginActivity(), scenario.getActivityFacilities()),
							FacilitiesUtils.toFacility(trip.getDestinationActivity(), scenario.getActivityFacilities()),
							tracker.getTime().seconds(), plan.getPerson(), trip.getTripAttributes());
					if (elements == null || elements.isEmpty()) {
						throw new IllegalStateException("No " + mode + " route for " + plan.getPerson().getId());
					}
					PlanRouter.putVehicleFromOldTripIntoNewTripIfMeaningful(trip, elements);
					TripRouter.insertTrip(plan, trip.getOriginActivity(), elements, trip.getDestinationActivity());
					rerouted++;
					if (elements.stream().anyMatch(e -> e instanceof Leg l && DrtPtConfigGroup.DRT_MODE.equals(l.getMode()))) {
						withDrt++;
					}
				}
				tracker.addElements(elements);
			}
			return new long[] { rerouted, withDrt };
		}
	}

	/** Runs once, for the first person that is prepared; then writes {@code drt_startup_reroute.csv}. */
	public static final class Preparation implements PersonPrepareForSimAlgorithm {
		private final Scenario scenario;
		private final Provider<Worker> workers;
		private final Result result;
		private final OutputDirectoryHierarchy output;
		private boolean done;

		@Inject
		public Preparation(Scenario scenario, Provider<Worker> workers, Result result, OutputDirectoryHierarchy output) {
			this.scenario = scenario;
			this.workers = workers;
			this.result = result;
			this.output = output;
		}

		@Override
		public synchronized void run(Person ignored) {
			if (done) {
				return;
			}
			Report report = DrtPtStartupReroute.run(scenario, scenario.getConfig().global().getNumberOfThreads(), workers);
			result.set(report);
			LOG.info("DRT start-up reroute: {} trips on removed lines rerouted ({} now contain a drt leg, {} do not), "
					+ "{} plans checked", report.tripsRerouted(), report.tripsWithDrt(), report.tripsWithoutDrt(),
					report.plansChecked());
			try (BufferedWriter writer = Files.newBufferedWriter(Path.of(output.getOutputFilename("drt_startup_reroute.csv")),
					StandardCharsets.UTF_8)) {
				writer.write("plans_checked,trips_rerouted,trips_with_drt,trips_without_drt\n");
				writer.write(report.plansChecked() + "," + report.tripsRerouted() + "," + report.tripsWithDrt() + ","
						+ report.tripsWithoutDrt() + "\n");
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
			done = true;
		}
	}
}
