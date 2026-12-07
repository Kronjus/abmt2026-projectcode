package org.eqasim.switzerland.ch_cmdp.mode_choice.costs;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.eqasim.switzerland.ch_cmdp.drtpt.DrtLegs;
import org.junit.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.population.PopulationUtils;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

public class TestSwissPtCostModelDrtSurcharge {
	private Leg drtLeg() {
		Leg leg = PopulationUtils.createLeg("drt");
		DrtLegs.setStops(leg, Id.create("a", TransitStopFacility.class), Id.create("b", TransitStopFacility.class));
		return leg;
	}

	private SwissPtCostModel model() {
		// the surcharge does not need the collaborators
		return new SwissPtCostModel(null, null, null, null);
	}

	@Test
	public void surchargeDefaultsToZero() {
		List<PlanElement> elements = List.of(drtLeg(), PopulationUtils.createLeg("pt"));
		assertEquals(0.0, model().drtSurcharge_CHF(elements), 1e-12);
	}

	@Test
	public void surchargeIsChargedPerRewrittenDrtLegOnly() {
		SwissPtCostModel model = model();
		model.setDrtFareSurcharge(2.5);

		assertEquals(5.0, model.drtSurcharge_CHF(List.of(drtLeg(), PopulationUtils.createLeg("pt"), drtLeg())), 1e-12);
		// a bus-only trip and a plain drt leg without stop attributes are not charged
		assertEquals(0.0, model.drtSurcharge_CHF(List.of(PopulationUtils.createLeg("pt"))), 1e-12);
		assertEquals(0.0, model.drtSurcharge_CHF(List.of(PopulationUtils.createLeg("drt"))), 1e-12);
	}
}
