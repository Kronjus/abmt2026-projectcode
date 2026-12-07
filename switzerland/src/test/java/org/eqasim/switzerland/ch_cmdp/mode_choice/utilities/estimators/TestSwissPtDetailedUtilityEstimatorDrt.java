package org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.estimators;

import static org.junit.Assert.assertEquals;

import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtPtVariables;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCmdpModeParameters;
import org.junit.Before;
import org.junit.Test;

/** The utility of a pt alternative with DRT legs: the bus coefficients on the expected DRT times, plus the constant. */
public class TestSwissPtDetailedUtilityEstimatorDrt {
	private SwissCmdpModeParameters parameters;
	private SwissPtDetailedUtilityEstimator estimator;

	@Before
	public void setUp() {
		parameters = SwissCmdpModeParameters.buildDefault();
		parameters.pt.betaInVehicleTime_u_min = -0.02;
		parameters.pt.betaWaitingTime_u_min = -0.035;
		parameters.pt.inVehicleTimeExponent = 0.9;
		parameters.pt.waitingTimeExponent = 0.8;
		parameters.timeScale_min = 2.0;
		// the collaborators are not needed by the methods that are tested here
		estimator = new SwissPtDetailedUtilityEstimator(parameters, null, null, null, null);
	}

	private DrtPtVariables drt(double inVehicle, double waiting, int legs, double constant) {
		return new DrtPtVariables(inVehicle, waiting, 3.0, 0, 3.5, 3.0, legs, inVehicle, waiting, constant);
	}

	@Test
	public void theTimesOfADrtLegUseTheBusCoefficientsByHand() {
		DrtPtVariables v = drt(10.0, 5.0, 1, 0.0);

		// the formula of a bus leg: beta * (time / timeScale) ^ exponent, with the in-vehicle and the waiting coefficients
		double inVehicle = -0.02 * Math.pow(10.0 / 2.0, 0.9);
		double waiting = -0.035 * Math.pow(5.0 / 2.0, 0.8);
		assertEquals(inVehicle, estimator.estimateInVehicleTimeUtility(v), 1e-12);
		assertEquals(waiting, estimator.estimateWaitingTimeUtility(v), 1e-12);
	}

	@Test
	public void withRejectionTheUtilityFollowsTheExpectedTimesByHand() {
		// r = 0.25: waiting 0.75 * 5 = 3.75 min, in vehicle 0.75 * 10 + 0.25 * 26.667 = 14.1667 min
		DrtPtVariables risky = drt(0.75 * 10.0 + 0.25 * (1600.0 / 60.0), 0.75 * 5.0, 1, 0.0);
		double inVehicle = -0.02 * Math.pow(risky.inVehicleTime_min / 2.0, 0.9);
		double waiting = -0.035 * Math.pow(3.75 / 2.0, 0.8);
		assertEquals(inVehicle, estimator.estimateInVehicleTimeUtility(risky), 1e-12);
		assertEquals(waiting, estimator.estimateWaitingTimeUtility(risky), 1e-12);
	}

	@Test
	public void theConstantChangesTheUtilityByExactlyThatConstantPerDrtLeg() {
		assertEquals(0.0, estimator.estimateDrtUtility(drt(10.0, 5.0, 1, 0.0)), 0.0);
		assertEquals(-0.3, estimator.estimateDrtUtility(drt(10.0, 5.0, 1, -0.3)), 1e-12);
		assertEquals(-0.6, estimator.estimateDrtUtility(drt(20.0, 10.0, 2, -0.3)), 1e-12);
	}

	@Test
	public void aTripWithoutDrtLegsHasNoDrtUtility() {
		PtVariables plain = new PtVariables(10.0, 5.0, 3.0, 0, 3.5, 3.0);
		assertEquals(0.0, estimator.estimateDrtUtility(plain), 0.0);
	}
}
