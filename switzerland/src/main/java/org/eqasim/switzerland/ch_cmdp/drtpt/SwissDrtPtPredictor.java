package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.List;

import org.eqasim.core.simulation.mode_choice.cost.CostModel;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PredictorUtils;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.pt.routes.TransitPassengerRoute;

import com.google.inject.Inject;
import com.google.inject.name.Named;

/**
 * {@link PtPredictor} that also handles the {@code drt} legs of a pt trip (spec 4.3). Trips without a DRT leg are
 * predicted by the unchanged parent, so S0 is not affected.
 *
 * <p>A DRT leg is treated like a PT leg:
 * <ul>
 * <li>it is a vehicular stage, so it counts for the line switches;</li>
 * <li>its time enters the bus coefficients: the expected wait goes to the waiting time (times
 * {@code drtWaitMultiplier}), the expected ride goes to the in-vehicle time;</li>
 * <li>the expected rejection: with the rejection rate r, the expected time is
 * {@code (1 - r) * (W + T) + r * T_reject}. The wait and the ride are weighted with {@code 1 - r}, and the time of the
 * rejection fallback {@code r * T_reject} is charged at the in-vehicle coefficient, as the fallback leg is scored in the
 * mobsim. Nobody is ruled out: a high r only makes the alternative less attractive;</li>
 * <li>the fare is the one of the replaced bus stop pair, through the cost model that reads the stops of the leg.</li>
 * </ul>
 *
 * <p>The wait of a DRT leg always counts, also if it is the first vehicular stage. For a timetable the agent can avoid
 * the first wait by departing at the right time, which is why the parent leaves it out; for on-demand service the wait
 * starts when the agent requests the vehicle and cannot be avoided by timing.
 */
public class SwissDrtPtPredictor extends PtPredictor {
	private final DrtExpectations expectations;
	private final DrtPtConfigGroup config;

	@Inject
	public SwissDrtPtPredictor(@Named("pt") CostModel costModel, DrtExpectations expectations, Config matsimConfig) {
		this(costModel, expectations, ConfigUtils.addOrGetModule(matsimConfig, DrtPtConfigGroup.class));
	}

	public SwissDrtPtPredictor(CostModel costModel, DrtExpectations expectations, DrtPtConfigGroup config) {
		super(costModel);
		this.expectations = expectations;
		this.config = config;
	}

	@Override
	public PtVariables predict(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		if (DrtLegs.countDrtPtLegs(elements) == 0) {
			return super.predict(person, trip, elements);
		}

		int numberOfVehicularTrips = 0;
		boolean isFirstWaitingTime = true;

		double inVehicleTime_min = 0.0;
		double waitingTime_min = 0.0;
		double accessEgressTime_min = 0.0;

		int numberOfDrtLegs = 0;
		double drtInVehicleTime_min = 0.0;
		double drtWaitingTime_min = 0.0;

		for (PlanElement element : elements) {
			if (!(element instanceof Leg leg)) {
				continue;
			}

			if (DrtLegs.isDrtPtLeg(leg)) {
				double r = expectations.rejection(leg);
				double wait = expectations.wait_s(leg) / 60.0 * config.drtWaitMultiplier;
				double ride = expectations.rideTime_s(leg) / 60.0;
				double reject = expectations.rejectionFallbackTime_s(leg) / 60.0;

				double expectedWait = (1.0 - r) * wait;
				double expectedRide = (1.0 - r) * ride + r * reject;

				waitingTime_min += expectedWait;
				inVehicleTime_min += expectedRide;
				drtWaitingTime_min += expectedWait;
				drtInVehicleTime_min += expectedRide;
				numberOfDrtLegs++;
				numberOfVehicularTrips++;
				// a stage after a DRT leg is a transfer: its wait cannot be avoided by timing the departure
				isFirstWaitingTime = false;
				continue;
			}

			switch (leg.getMode()) {
			case TransportMode.walk:
			case TransportMode.non_network_walk:
				accessEgressTime_min += leg.getTravelTime().seconds() / 60.0;
				break;
			case TransportMode.transit_walk:
				waitingTime_min += leg.getTravelTime().seconds() / 60.0;
				break;
			case TransportMode.pt:
				TransitPassengerRoute route = (TransitPassengerRoute) leg.getRoute();

				double departureTime = leg.getDepartureTime().seconds();
				double waitingTime = route.getBoardingTime().seconds() - departureTime;
				double inVehicleTime = leg.getTravelTime().seconds() - waitingTime;

				inVehicleTime_min += inVehicleTime / 60.0;

				if (!isFirstWaitingTime) {
					waitingTime_min += waitingTime / 60.0;
				} else {
					isFirstWaitingTime = false;
				}

				numberOfVehicularTrips++;
				break;
			default:
				throw new IllegalStateException("Unknown mode in PT trip: " + leg.getMode());
			}
		}

		int numberOfLineSwitches = Math.max(0, numberOfVehicularTrips - 1);
		double cost_CHF = getCostModel().calculateCost_MU(person, trip, elements);
		double euclideanDistance_km = PredictorUtils.calculateEuclideanDistance_km(trip);

		return new DrtPtVariables(inVehicleTime_min, waitingTime_min, accessEgressTime_min, numberOfLineSwitches, cost_CHF,
				euclideanDistance_km, numberOfDrtLegs, drtInVehicleTime_min, drtWaitingTime_min, config.drtConstant);
	}
}
