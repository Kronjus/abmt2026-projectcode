package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.List;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * How a DRT leg inside a {@code pt} trip is recognised and which stops it connects.
 *
 * <p>The leg rewrite (spec 4.2) turns a leg on a synthetic route into a leg of mode
 * {@code drt} and stores the boarding and alighting stop facility on the leg as
 * attributes. Everything downstream that has to treat the leg as a PT leg (fare,
 * utility) reads the stops from here, so there is one source of truth.
 */
public final class DrtLegs {
	public static final String ATTRIBUTE_ACCESS_STOP = "drtpt.accessStopId";
	public static final String ATTRIBUTE_EGRESS_STOP = "drtpt.egressStopId";

	private DrtLegs() {
	}

	/** True for a {@code drt} leg that was produced by the rewrite of a synthetic PT leg. */
	public static boolean isDrtPtLeg(Leg leg) {
		return DrtPtConfigGroup.DRT_MODE.equals(leg.getMode())
				&& leg.getAttributes().getAttribute(ATTRIBUTE_ACCESS_STOP) != null
				&& leg.getAttributes().getAttribute(ATTRIBUTE_EGRESS_STOP) != null;
	}

	public static void setStops(Leg leg, Id<TransitStopFacility> access, Id<TransitStopFacility> egress) {
		leg.getAttributes().putAttribute(ATTRIBUTE_ACCESS_STOP, access.toString());
		leg.getAttributes().putAttribute(ATTRIBUTE_EGRESS_STOP, egress.toString());
	}

	public static Id<TransitStopFacility> accessStop(Leg leg) {
		return Id.create(String.valueOf(leg.getAttributes().getAttribute(ATTRIBUTE_ACCESS_STOP)),
				TransitStopFacility.class);
	}

	public static Id<TransitStopFacility> egressStop(Leg leg) {
		return Id.create(String.valueOf(leg.getAttributes().getAttribute(ATTRIBUTE_EGRESS_STOP)),
				TransitStopFacility.class);
	}

	public static int countDrtPtLegs(List<? extends PlanElement> elements) {
		int count = 0;
		for (PlanElement element : elements) {
			if (element instanceof Leg leg && isDrtPtLeg(leg)) {
				count++;
			}
		}
		return count;
	}
}
