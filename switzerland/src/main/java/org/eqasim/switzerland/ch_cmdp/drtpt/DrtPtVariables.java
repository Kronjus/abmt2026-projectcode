package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;

/**
 * The variables of a pt alternative that contains DRT legs. The time variables of {@link PtVariables} already include the
 * expected DRT times (so the bus coefficients apply to them); the extra fields are for the constant per DRT leg and for
 * the logs.
 */
public class DrtPtVariables extends PtVariables {
	public final int numberOfDrtLegs;
	/** Expected time in the vehicle on DRT legs, including the rejection fallback time, in minutes. */
	public final double drtInVehicleTime_min;
	/** Expected wait on DRT legs, with {@code drtWaitMultiplier} applied, in minutes. */
	public final double drtWaitingTime_min;
	/** Utility added per DRT leg ({@code drtConstant}). */
	public final double drtConstant;

	public DrtPtVariables(double inVehicleTime_min, double waitingTime_min, double accessEgressTime_min,
			int numberOfLineSwitches, double cost_MU, double euclideanDistance_km, int numberOfDrtLegs,
			double drtInVehicleTime_min, double drtWaitingTime_min, double drtConstant) {
		super(inVehicleTime_min, waitingTime_min, accessEgressTime_min, numberOfLineSwitches, cost_MU,
				euclideanDistance_km);
		this.numberOfDrtLegs = numberOfDrtLegs;
		this.drtInVehicleTime_min = drtInVehicleTime_min;
		this.drtWaitingTime_min = drtWaitingTime_min;
		this.drtConstant = drtConstant;
	}
}
