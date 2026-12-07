package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.DefaultDistanceBasedCalculator;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPtRoutePredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPtLegVariables;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPtVariables;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.Authority;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.NetworkOfDistances;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.ZonalRegistry;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.Zone;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.core.population.PopulationUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * A trip that used a bus on line 533 in S0 must get the same fare in S1 when it uses a DRT leg
 * between the same stops, also when the DRT leg is part of one journey with a train leg.
 */
public class TestDrtLegPricing {
	private final TransitScheduleFactory factory = new TransitScheduleFactoryImpl();
	private final TransitSchedule schedule = factory.createTransitSchedule();

	private TransitStopFacility stop(String number, String name) {
		TransitStopFacility facility = factory.createTransitStopFacility(
				Id.create(number + ":0:1.link:L" + number, TransitStopFacility.class), new Coord(0, 0), false);
		facility.setName(name);
		facility.setLinkId(Id.createLinkId("L" + number));
		schedule.addStopFacility(facility);
		return facility;
	}

	private TransitLine line(String lineId, String routeId, String mode, TransitStopFacility... stops) {
		TransitLine line = factory.createTransitLine(Id.create(lineId, TransitLine.class));
		List<TransitRouteStop> routeStops = new ArrayList<>();
		double offset = 0.0;
		for (TransitStopFacility stop : stops) {
			routeStops.add(factory.createTransitRouteStop(stop, offset, offset));
			offset += 120.0;
		}
		line.addRoute(factory.createTransitRoute(Id.create(routeId, TransitRoute.class), null, routeStops, mode));
		schedule.addTransitLine(line);
		return line;
	}

	private Leg busLeg(TransitLine line, TransitStopFacility from, TransitStopFacility to, double distance,
			double departure) {
		TransitRoute route = line.getRoutes().values().iterator().next();
		DefaultTransitPassengerRoute passengerRoute = new DefaultTransitPassengerRoute(from, line, route, to);
		passengerRoute.setDistance(distance);
		Leg leg = PopulationUtils.createLeg("pt");
		leg.setRoute(passengerRoute);
		leg.setDepartureTime(departure);
		leg.setTravelTime(600.0);
		return leg;
	}

	private Leg drtLeg(TransitStopFacility from, TransitStopFacility to, double distance, double departure) {
		DrtRoute route = new DrtRoute(from.getLinkId(), to.getLinkId());
		route.setDistance(distance);
		Leg leg = PopulationUtils.createLeg("drt");
		leg.setRoute(route);
		leg.setDepartureTime(departure);
		leg.setTravelTime(600.0);
		DrtLegs.setStops(leg, from.getId(), to.getId());
		return leg;
	}

	private SwissPtRoutePredictor predictor(TransitStopFacility... covered) {
		Authority authority = new Authority("Mobilis", 5, "zonal");
		Zone.Builder zone = new Zone.Builder(authority, "zone-1");
		for (TransitStopFacility stop : covered) {
			zone.addStopId(stop.getId().toString().split("[:\\.]")[0]);
		}
		ZonalRegistry registry = new ZonalRegistry(List.of(authority), List.of(zone.build()));
		return new SwissPtRoutePredictor(schedule, registry, new NetworkOfDistances());
	}

	private double price(SwissPtVariables variables) {
		DefaultDistanceBasedCalculator calculator = new DefaultDistanceBasedCalculator(0.38, 4.08, -0.00022);
		double total = 0.0;
		for (Map.Entry<String, List<SwissPtLegVariables>> entry : variables.getPricingStrategy().entrySet()) {
			total += calculator.calculatePrice(entry.getKey(), entry.getValue(), false, null);
		}
		return total;
	}

	private void assertSameStages(SwissPtVariables expected, SwissPtVariables actual) {
		assertEquals(expected.legVariables.size(), actual.legVariables.size());
		for (int i = 0; i < expected.legVariables.size(); i++) {
			SwissPtLegVariables e = expected.legVariables.get(i);
			SwissPtLegVariables a = actual.legVariables.get(i);
			assertEquals(e.fromNode, a.fromNode);
			assertEquals(e.toNode, a.toNode);
			assertEquals(e.fromNodeName, a.fromNodeName);
			assertEquals(e.toNodeName, a.toNodeName);
			assertEquals(e.networkDistance, a.networkDistance, 1e-9);
			assertEquals(e.departureTime, a.departureTime, 1e-9);
			assertEquals(e.arrivalTime, a.arrivalTime, 1e-9);
			assertEquals(e.zones.keySet(), a.zones.keySet());
		}
		assertEquals(expected.getPricingStrategy().keySet(), actual.getPricingStrategy().keySet());
	}

	@Test
	public void drtLegIsPricedLikeTheBusLegBetweenTheSameStops() {
		TransitStopFacility joliVal = stop("100", "Avenches, Joli-Val");
		TransitStopFacility hotel = stop("200", "Avenches, Hotel de Ville");
		TransitStopFacility gare = stop("300", "Avenches, gare");
		TransitLine line533 = line("92-533-j26-1", "r533", "bus", joliVal, hotel, gare);

		SwissPtRoutePredictor predictor = predictor(joliVal, hotel, gare);

		List<PlanElement> s0 = List.of(busLeg(line533, joliVal, gare, 3200.0, 8 * 3600.0));
		List<PlanElement> s1 = List.of(drtLeg(joliVal, gare, 3200.0, 8 * 3600.0));

		SwissPtVariables bus = predictor.predictPtVariables(s0);
		SwissPtVariables drt = predictor.predictPtVariables(s1);

		assertEquals(1, drt.legVariables.size());
		assertSameStages(bus, drt);
		assertTrue(price(bus) > 0.0);
		assertEquals(price(bus), price(drt), 1e-12);
	}

	@Test
	public void drtPlusTrainIsOneTicketLikeBusPlusTrain() {
		TransitStopFacility joliVal = stop("100", "Avenches, Joli-Val");
		TransitStopFacility gare = stop("300", "Avenches, gare");
		TransitStopFacility payerne = stop("400", "Payerne, gare");
		TransitLine line533 = line("92-533-j26-1", "r533", "bus", joliVal, gare);
		TransitLine train = line("S-train", "rS", "rail", gare, payerne);

		SwissPtRoutePredictor predictor = predictor(joliVal, gare, payerne);

		List<PlanElement> s0 = List.of(busLeg(line533, joliVal, gare, 3200.0, 8 * 3600.0),
				busLeg(train, gare, payerne, 12000.0, 8 * 3600.0 + 900.0));
		List<PlanElement> s1 = List.of(drtLeg(joliVal, gare, 3200.0, 8 * 3600.0),
				busLeg(train, gare, payerne, 12000.0, 8 * 3600.0 + 900.0));

		SwissPtVariables bus = predictor.predictPtVariables(s0);
		SwissPtVariables drt = predictor.predictPtVariables(s1);

		assertSameStages(bus, drt);
		// DRT plus train is one ticket: both legs fall into the same pricing group
		assertEquals(1, drt.getPricingStrategy().size());
		assertEquals(2, drt.getPricingStrategy().values().iterator().next().size());
		assertEquals(price(bus), price(drt), 1e-12);
	}

	@Test
	public void legModeAloneDoesNotMakeADrtLegAPtLeg() {
		Link none = null;
		Leg leg = PopulationUtils.createLeg("drt");
		// no stop attributes: not a rewritten PT leg
		assertFalse(DrtLegs.isDrtPtLeg(leg));
		assertEquals(0, DrtLegs.countDrtPtLegs(List.of(leg)));
	}

	@Test
	public void countsOnlyRewrittenDrtLegs() {
		TransitStopFacility a = stop("100", "A");
		TransitStopFacility b = stop("200", "B");
		Leg drt = drtLeg(a, b, 1000.0, 0.0);
		Leg walk = PopulationUtils.createLeg("walk");
		assertTrue(DrtLegs.isDrtPtLeg(drt));
		assertEquals(1, DrtLegs.countDrtPtLegs(List.of(walk, drt, walk)));
		assertEquals(a.getId(), DrtLegs.accessStop(drt));
		assertEquals(b.getId(), DrtLegs.egressStop(drt));
	}
}
