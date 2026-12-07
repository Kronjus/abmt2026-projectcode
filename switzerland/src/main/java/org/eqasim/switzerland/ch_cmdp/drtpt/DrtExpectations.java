package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.matsim.api.core.v01.population.Leg;

/**
 * What the agent can expect of a DRT leg when choosing the mode (spec 4.3). One source of truth: the same estimates
 * that build the synthetic lines of the routing copy. All times in seconds.
 */
public interface DrtExpectations {
	/** Expected wait for the vehicle at the boarding stop. */
	double wait_s(Leg drtLeg);

	/** Expected time in the vehicle. */
	double rideTime_s(Leg drtLeg);

	/** Expected share of requests like this one that are rejected, between 0 and 1. */
	double rejection(Leg drtLeg);

	/** Time that the rejection fallback takes for this leg, the same formula as in the mobsim (spec 4.4). */
	double rejectionFallbackTime_s(Leg drtLeg);
}
