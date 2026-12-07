package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eqasim.core.simulation.mode_choice.cost.CostModel;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.junit.Before;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.population.PopulationUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/** Step 6: the PT predictor handles drt legs: times, expected rejection, constant, transfers, fare, S0 unchanged. */
public class TestSwissDrtPtPredictor {
	private static final double WAIT_S = 300.0;
	private static final double RIDE_S = 600.0;
	private static final double UNSHARED_S = 500.0;
	private static final double COST = 3.5;

	private final TransitScheduleFactory factory = new TransitScheduleFactoryImpl();
	private DrtPtConfigGroup config;
	private double rejection;
	private CostModel cost;
	private Person person;

	/** Expectations that follow the production formula for the rejection fallback time. */
	private final DrtExpectations expectations = new DrtExpectations() {
		@Override
		public double wait_s(Leg leg) {
			return WAIT_S;
		}

		@Override
		public double rideTime_s(Leg leg) {
			return RIDE_S;
		}

		@Override
		public double rejection(Leg leg) {
			return rejection;
		}

		@Override
		public double rejectionFallbackTime_s(Leg leg) {
			return DrtPtExpectations.rejectionFallbackTime_s(config, ((DrtRoute) leg.getRoute()).getDirectRideTime());
		}
	};

	@Before
	public void setUp() {
		config = new DrtPtConfigGroup();
		rejection = 0.0;
		cost = (p, t, e) -> COST;
		person = PopulationUtils.getFactory().createPerson(Id.createPersonId("p"));
	}

	private TransitStopFacility stop(String id) {
		TransitStopFacility f = factory.createTransitStopFacility(Id.create(id, TransitStopFacility.class), new Coord(0, 0),
				false);
		f.setLinkId(Id.createLinkId("l"));
		return f;
	}

	private Leg walk(String mode, double seconds) {
		Leg leg = PopulationUtils.createLeg(mode);
		leg.setTravelTime(seconds);
		return leg;
	}

	private Activity interaction() {
		return PopulationUtils.createActivityFromCoord("pt interaction", new Coord(0, 0));
	}

	private Leg drt() {
		DrtRoute route = new DrtRoute(Id.createLinkId("l"), Id.createLinkId("l"));
		route.setDirectRideTime(UNSHARED_S);
		Leg leg = PopulationUtils.createLeg("drt");
		leg.setRoute(route);
		leg.setDepartureTime(8 * 3600.0);
		leg.setTravelTime(WAIT_S + RIDE_S);
		DrtLegs.setStops(leg, Id.create("a", TransitStopFacility.class), Id.create("b", TransitStopFacility.class));
		return leg;
	}

	/** A real pt leg: waits 120 s, rides 480 s. */
	private Leg bus(double departure) {
		TransitLine line = factory.createTransitLine(Id.create("bus", TransitLine.class));
		TransitRoute route = factory.createTransitRoute(Id.create("r", TransitRoute.class), null,
				List.of(factory.createTransitRouteStop(stop("x"), 0, 0), factory.createTransitRouteStop(stop("y"), 480, 480)),
				"bus");
		line.addRoute(route);
		DefaultTransitPassengerRoute passenger = new DefaultTransitPassengerRoute(stop("x"), line, route, stop("y"));
		passenger.setBoardingTime(departure + 120.0);
		Leg leg = PopulationUtils.createLeg("pt");
		leg.setRoute(passenger);
		leg.setDepartureTime(departure);
		leg.setTravelTime(120.0 + 480.0);
		return leg;
	}

	private PtVariables predict(PtPredictor predictor, PlanElement... elements) {
		Activity from = PopulationUtils.createActivityFromCoord("home", new Coord(0, 0));
		Activity to = PopulationUtils.createActivityFromCoord("work", new Coord(3000, 0));
		DiscreteModeChoiceTrip trip = new DiscreteModeChoiceTrip(from, to, "pt", List.of(elements), 0, 0, 0,
				new AttributesImpl());
		return predictor.predictVariables(person, trip, List.of(elements));
	}

	private SwissDrtPtPredictor predictor() {
		return new SwissDrtPtPredictor(cost, expectations, config);
	}

	private PlanElement[] drtTrip() {
		return new PlanElement[] { walk("walk", 120), interaction(), drt(), interaction(), walk("walk", 60) };
	}

	@Test
	public void withoutRejectionADrtLegIsTheExpectedWaitAndRideAtTheBusCoefficients() {
		PtVariables v = predict(predictor(), drtTrip());

		assertEquals(RIDE_S / 60.0, v.inVehicleTime_min, 1e-9); // 10 min in the vehicle
		assertEquals(WAIT_S / 60.0, v.waitingTime_min, 1e-9); // 5 min of waiting
		assertEquals(3.0, v.accessEgressTime_min, 1e-9); // 2 min + 1 min of walking
		assertEquals(0, v.numberOfLineSwitches);
		assertEquals(COST, v.cost_MU, 1e-12);

		DrtPtVariables d = (DrtPtVariables) v;
		assertEquals(1, d.numberOfDrtLegs);
		assertEquals(10.0, d.drtInVehicleTime_min, 1e-9);
		assertEquals(5.0, d.drtWaitingTime_min, 1e-9);
	}

	@Test
	public void theWaitOfADrtLegAlwaysCountsAlsoAsTheFirstStage() {
		// a bus as the first stage does not count its wait (the agent departs at the right time), a DRT leg does
		PtVariables bus = predict(new PtPredictor(cost),
				walk("walk", 120), interaction(), bus(8 * 3600.0), interaction(), walk("walk", 60));
		assertEquals(0.0, bus.waitingTime_min, 1e-9);
		assertEquals(8.0, bus.inVehicleTime_min, 1e-9);

		PtVariables drt = predict(predictor(), drtTrip());
		assertEquals(5.0, drt.waitingTime_min, 1e-9);
	}

	@Test
	public void theExpectedRejectionChangesTheTimesByExactlyTheExpectedValueFormula() {
		PtVariables sure = predict(predictor(), drtTrip());

		rejection = 0.25;
		PtVariables risky = predict(predictor(), drtTrip());

		double reject = (2.0 * UNSHARED_S + 600.0) / 60.0; // 1600 s: the fallback of the mobsim, the same formula
		// expectedTime = (1 - r) * (W + T) + r * T_reject, the fallback time is charged at the in-vehicle coefficient
		assertEquals(0.75 * 5.0, risky.waitingTime_min, 1e-9);
		assertEquals(0.75 * 10.0 + 0.25 * reject, risky.inVehicleTime_min, 1e-9);
		double expectedTotal = 0.75 * (5.0 + 10.0) + 0.25 * reject;
		assertEquals(expectedTotal, risky.waitingTime_min + risky.inVehicleTime_min, 1e-9);

		// the change against r = 0 is exactly the difference of the expected times
		assertEquals(expectedTotal - 15.0, (risky.waitingTime_min + risky.inVehicleTime_min)
				- (sure.waitingTime_min + sure.inVehicleTime_min), 1e-9);
		// a high rejection rate makes the alternative worse: more time than without rejection
		assertTrue(risky.waitingTime_min + risky.inVehicleTime_min > sure.waitingTime_min + sure.inVehicleTime_min);
	}

	@Test
	public void certainRejectionChargesOnlyTheFallbackAtTheInVehicleCoefficient() {
		rejection = 1.0;
		PtVariables v = predict(predictor(), drtTrip());
		assertEquals(0.0, v.waitingTime_min, 1e-9);
		assertEquals((2.0 * UNSHARED_S + 600.0) / 60.0, v.inVehicleTime_min, 1e-9);
	}

	@Test
	public void theWaitMultiplierScalesOnlyTheWait() {
		config.drtWaitMultiplier = 2.0;
		PtVariables v = predict(predictor(), drtTrip());
		assertEquals(10.0, v.waitingTime_min, 1e-9);
		assertEquals(10.0, v.inVehicleTime_min, 1e-9);
	}

	@Test
	public void theRejectionPenaltyParametersAreUsed() {
		rejection = 1.0;
		config.rejectionTimeFactor = 3.0;
		config.rejectionFixedSeconds = 300.0;
		assertEquals((3.0 * UNSHARED_S + 300.0) / 60.0, predict(predictor(), drtTrip()).inVehicleTime_min, 1e-9);
	}

	@Test
	public void theConstantIsChargedPerDrtLeg() {
		config.drtConstant = -0.3;
		DrtPtVariables one = (DrtPtVariables) predict(predictor(), drtTrip());
		assertEquals(-0.3, one.drtConstant, 1e-12);
		assertEquals(1, one.numberOfDrtLegs);

		DrtPtVariables two = (DrtPtVariables) predict(predictor(), walk("walk", 60), interaction(), drt(), interaction(),
				drt(), interaction(), walk("walk", 60));
		assertEquals(2, two.numberOfDrtLegs);
	}

	@Test
	public void aDrtLegCountsAsAPtBoardingForTheTransfers() {
		// drt then a bus: two vehicular stages, one line switch
		PtVariables mixed = predict(predictor(), walk("walk", 60), interaction(), drt(), interaction(), bus(8 * 3600.0 + 900),
				interaction(), walk("walk", 60));
		assertEquals(1, mixed.numberOfLineSwitches);
		// the wait of the bus is the second wait: it counts, plus the wait of the DRT leg
		assertEquals(5.0 + 2.0, mixed.waitingTime_min, 1e-9);
		assertEquals(10.0 + 8.0, mixed.inVehicleTime_min, 1e-9);

		// two drt legs: one line switch, three stages: two
		PtVariables twice = predict(predictor(), walk("walk", 60), interaction(), drt(), interaction(), drt(), interaction(),
				walk("walk", 60));
		assertEquals(1, twice.numberOfLineSwitches);
	}

	@Test
	public void theFareComesFromTheCostModelWithTheLegsOfTheTrip() {
		// the cost model gets the elements with the drt leg and its stops: that is where the fare of the replaced bus
		// stop pair is computed (TestDrtLegPricing)
		boolean[] sawDrtLeg = { false };
		cost = (p, t, elements) -> {
			sawDrtLeg[0] = DrtLegs.countDrtPtLegs(elements) == 1;
			return 4.2;
		};
		PtVariables v = predict(predictor(), drtTrip());
		assertTrue(sawDrtLeg[0]);
		assertEquals(4.2, v.cost_MU, 1e-12);
	}

	@Test
	public void aTripWithoutADrtLegIsPredictedExactlyAsBeforeSoS0IsUnchanged() {
		PlanElement[] bus = { walk("walk", 120), interaction(), bus(8 * 3600.0), interaction(), bus(8 * 3600.0 + 900),
				interaction(), walk("walk", 60) };
		PtVariables core = predict(new PtPredictor(cost), bus);
		PtVariables swiss = predict(predictor(), bus);

		assertEquals(core.inVehicleTime_min, swiss.inVehicleTime_min, 0.0);
		assertEquals(core.waitingTime_min, swiss.waitingTime_min, 0.0);
		assertEquals(core.accessEgressTime_min, swiss.accessEgressTime_min, 0.0);
		assertEquals(core.numberOfLineSwitches, swiss.numberOfLineSwitches);
		assertEquals(core.cost_MU, swiss.cost_MU, 0.0);
		assertEquals(core.euclideanDistance_km, swiss.euclideanDistance_km, 0.0);
		assertTrue(!(swiss instanceof DrtPtVariables));
	}

	@Test(expected = IllegalStateException.class)
	public void anUnknownModeStillFailsInATripWithADrtLeg() {
		predict(predictor(), walk("walk", 60), interaction(), drt(), interaction(), walk("car", 60));
	}

	@Test(expected = IllegalStateException.class)
	public void aDrtLegWithoutStopsIsNotAPtLegAndFails() {
		Leg bare = PopulationUtils.createLeg("drt");
		bare.setTravelTime(100.0);
		// no stop attributes: not a rewritten pt leg. With a real drt leg next to it the predictor takes its own branch
		// and must refuse the unknown stage instead of silently ignoring it
		predict(predictor(), walk("walk", 60), interaction(), drt(), interaction(), bare, interaction(), walk("walk", 60));
	}

	@Test
	public void theRejectionFallbackTimeFormulaIsFactorTimesUnsharedPlusFixed() {
		assertEquals(1600.0, DrtPtExpectations.rejectionFallbackTime_s(config, 500.0), 1e-9);
		config.rejectionTimeFactor = 1.5;
		config.rejectionFixedSeconds = 0.0;
		assertEquals(750.0, DrtPtExpectations.rejectionFallbackTime_s(config, 500.0), 1e-9);
	}
}
