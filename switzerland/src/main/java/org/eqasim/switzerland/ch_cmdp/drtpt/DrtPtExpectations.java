package org.eqasim.switzerland.ch_cmdp.drtpt;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import com.google.inject.Inject;
import com.google.inject.Singleton;

/**
 * The expectations of the agents, from the {@link PooledDrtEstimator}, the same estimator that sets W and T of the
 * synthetic lines. It is fed by {@link DrtFeedbackListener} at the start of each iteration; before it has
 * observations it answers with the prior: wait {@code priorWaitMinutes}, ride time free-flow time times
 * {@code detourFactor}, rejection rate 0.
 */
@Singleton
public class DrtPtExpectations implements DrtExpectations {
	private final DrtPtRoutingData data;
	private final DrtPtConfigGroup config;
	private volatile PooledDrtEstimator estimator;

	@Inject
	public DrtPtExpectations(DrtPtRoutingData data, Config matsimConfig) {
		this.data = data;
		this.config = ConfigUtils.addOrGetModule(matsimConfig, DrtPtConfigGroup.class);

		DrtConfigGroup drt = MultiModeDrtConfigGroup.get(matsimConfig).getModalElements().stream()
				.filter(m -> DrtPtConfigGroup.DRT_MODE.equals(m.getMode())).findFirst().orElseThrow();
		double maxWait = drt.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet()
				.getMaxWaitTime();
		this.estimator = new PooledDrtEstimator(config, maxWait);
	}

	public PooledDrtEstimator estimator() {
		return estimator;
	}

	/** Replaces the estimator (at the start of an iteration, never during the replanning). */
	public void setEstimator(PooledDrtEstimator estimator) {
		this.estimator = estimator;
	}

	private String group(Id<TransitStopFacility> stop) {
		return String.valueOf(data.stops().get(stop).getAttributes().getAttribute("drtpt.group"));
	}

	private record Key(String group, int period, String from, String to, Id<TransitStopFacility> fromId,
			Id<TransitStopFacility> toId) {
	}

	private Key key(Leg leg) {
		Id<TransitStopFacility> from = DrtLegs.accessStop(leg);
		Id<TransitStopFacility> to = DrtLegs.egressStop(leg);
		return new Key(group(from), config.period(leg.getDepartureTime().seconds()), from.toString(), to.toString(),
				from, to);
	}

	@Override
	public double wait_s(Leg leg) {
		Key k = key(leg);
		return estimator.wait(k.group(), k.period(), k.from(), k.to()).value();
	}

	@Override
	public double rideTime_s(Leg leg) {
		Key k = key(leg);
		double freeFlow = data.freeFlow().between(data.stops().get(k.fromId()).getLinkId(),
				data.stops().get(k.toId()).getLinkId()).time_s();
		return estimator.rideTime(k.group(), k.period(), freeFlow);
	}

	@Override
	public double rejection(Leg leg) {
		Key k = key(leg);
		return estimator.rejection(k.group(), k.period(), k.from(), k.to()).value();
	}

	@Override
	public double rejectionFallbackTime_s(Leg leg) {
		double unshared = leg.getRoute() instanceof DrtRoute route ? route.getDirectRideTime() : Double.NaN;
		if (Double.isNaN(unshared) || unshared <= 0.0) {
			unshared = rideTime_s(leg) / config.detourFactor;
		}
		return rejectionFallbackTime_s(config, unshared);
	}

	/** The cost of a rejection: {@code rejectionTimeFactor * unshared ride time + rejectionFixedSeconds}. */
	public static double rejectionFallbackTime_s(DrtPtConfigGroup config, double unsharedRideTime_s) {
		return config.rejectionTimeFactor * unsharedRideTime_s + config.rejectionFixedSeconds;
	}
}
