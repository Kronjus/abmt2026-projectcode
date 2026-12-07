package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerEngine;
import org.matsim.contrib.dvrp.passenger.PassengerPickupActivity;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEvent;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEventHandler;
import org.matsim.core.mobsim.dsim.DSimComponentsMessageProcessor;
import org.matsim.core.mobsim.framework.MobsimAgent;
import org.matsim.core.mobsim.framework.MobsimDriverAgent;
import org.matsim.core.mobsim.framework.MobsimPassengerAgent;
import org.matsim.core.mobsim.qsim.TeleportationEngine;
import org.matsim.core.mobsim.qsim.agents.WithinDayAgentUtils;
import org.matsim.core.mobsim.qsim.InternalInterface;
import org.matsim.core.population.routes.RouteUtils;

/**
 * Teleport on rejection (spec 4.4, decision D3). Decorates the default DVRP passenger engine.
 *
 * <p>By default MATSim sets a passenger whose request was rejected to abort, so the agent is stuck for the rest of the day
 * and the results are biased. Here the agent instead executes the current leg as a teleported leg of mode
 * {@code drt_rejected} from the stop where they waited to the destination stop, with
 * {@code rejectionTimeFactor * unshared ride time + rejectionFixedSeconds}. Each rejection is counted
 * ({@link DrtRejectionStats}).
 *
 * <p>How it works without touching the internals of DVRP: the default engine is the event handler for the rejection
 * events, through the modal binding of the passenger engine. This decorator is bound there instead, so it receives the
 * events and the default engine never learns of a rejection and never aborts anyone. Everything else is delegated.
 * Rejections are handled in the first time step after the event, as the default engine does, so that the result does not
 * depend on the order in which the engines are stepped within a time step.
 */
public final class RejectionFallbackPassengerEngine
		implements PassengerEngine, PassengerRequestRejectedEventHandler, PassengerWaitingEventHandler {
	private static final Logger LOG = LogManager.getLogger(RejectionFallbackPassengerEngine.class);
	public static final String REJECTED_MODE = DrtPtConfigGroup.DRT_REJECTED_MODE;

	private record Departure(MobsimPassengerAgent agent, Id<Link> fromLink, DrtRejectionStats.Key key) {
	}

	private record Waiting(List<Id<Person>> persons, DrtRejectionStats.Key key) {
	}

	private final String mode;
	private final PassengerEngine delegate;
	private final TeleportationEngine teleportation;
	private final DrtPtConfigGroup config;
	private final DrtRejectionStats stats;
	private final Function<Id<Link>, String> groupOfLink;

	private final Map<Id<Person>, Departure> departed = new ConcurrentHashMap<>();
	private final Map<Id<Request>, Waiting> waiting = new ConcurrentHashMap<>();
	private final Queue<PassengerRequestRejectedEvent> rejected = new ConcurrentLinkedQueue<>();

	public RejectionFallbackPassengerEngine(String mode, PassengerEngine delegate, TeleportationEngine teleportation,
			DrtPtConfigGroup config, DrtRejectionStats stats, Function<Id<Link>, String> groupOfLink) {
		this.mode = mode;
		this.delegate = delegate;
		this.teleportation = teleportation;
		this.config = config;
		this.stats = stats;
		this.groupOfLink = groupOfLink;
	}

	// ---- events: the decorator is the handler, the delegate never gets the rejections ----

	@Override
	public void handleEvent(PassengerWaitingEvent event) {
		if (!mode.equals(event.getMode())) {
			return;
		}
		for (Id<Person> person : event.getPersonIds()) {
			Departure departure = departed.get(person);
			if (departure != null) {
				waiting.put(event.getRequestId(), new Waiting(event.getPersonIds(), departure.key()));
				stats.request(departure.key());
				return;
			}
		}
	}

	@Override
	public void handleEvent(PassengerRequestRejectedEvent event) {
		if (mode.equals(event.getMode())) {
			rejected.add(event);
		}
	}

	@Override
	public void reset(int iteration) {
		departed.clear();
		waiting.clear();
		rejected.clear();
	}

	// ---- the engine ----

	@Override
	public boolean handleDeparture(double now, MobsimAgent agent, Id<Link> fromLinkId) {
		if (mode.equals(agent.getMode()) && agent instanceof MobsimPassengerAgent passenger) {
			Leg leg = (Leg) WithinDayAgentUtils.getCurrentPlanElement(agent);
			double distance = leg.getRoute() == null ? 0.0 : leg.getRoute().getDistance();
			DrtRejectionStats.Key key = new DrtRejectionStats.Key(groupOfLink.apply(fromLinkId), config.period(now),
					config.distanceClass(distance));
			departed.put(agent.getId(), new Departure(passenger, fromLinkId, key));
		}
		return delegate.handleDeparture(now, agent, fromLinkId);
	}

	@Override
	public void doSimStep(double time) {
		Iterator<PassengerRequestRejectedEvent> iterator = rejected.iterator();
		while (iterator.hasNext()) {
			PassengerRequestRejectedEvent event = iterator.next();
			if (event.getTime() >= time) {
				break; // the events come in time order, handled in the first step after the event
			}
			Waiting request = waiting.get(event.getRequestId());
			if (request == null) {
				continue; // the waiting event has not been handled yet, try again in the next step
			}
			iterator.remove();
			waiting.remove(event.getRequestId());
			stats.rejection(request.key());
			for (Id<Person> person : request.persons()) {
				Departure departure = departed.remove(person);
				if (departure != null) {
					teleport(time, departure);
				}
			}
		}

		delegate.doSimStep(time);
		teleportation.doSimStep(time);
	}

	/** The current leg becomes a teleported leg of mode drt_rejected. */
	private void teleport(double now, Departure departure) {
		MobsimPassengerAgent agent = departure.agent();
		Leg leg = (Leg) WithinDayAgentUtils.getCurrentPlanElement(agent); // makes the plan modifiable

		Route original = leg.getRoute();
		double unshared = original instanceof DrtRoute route ? route.getDirectRideTime() : Double.NaN;
		if (Double.isNaN(unshared) || unshared <= 0.0) {
			unshared = leg.getTravelTime().isDefined() ? leg.getTravelTime().seconds() : 0.0;
		}
		double travelTime = DrtPtExpectations.rejectionFallbackTime_s(config, unshared);

		Route fallback = RouteUtils.createGenericRouteImpl(original.getStartLinkId(), original.getEndLinkId());
		fallback.setTravelTime(travelTime);
		fallback.setDistance(original.getDistance());

		leg.setMode(REJECTED_MODE);
		leg.setRoute(fallback);
		leg.setTravelTime(travelTime);
		leg.getAttributes().putAttribute("drtpt.rejected", true);

		LOG.debug("Request of {} rejected, teleported for {} s", agent.getId(), travelTime);
		teleportation.handleDeparture(now, agent, departure.fromLink());
	}

	@Override
	public void setInternalInterface(InternalInterface internalInterface) {
		delegate.setInternalInterface(internalInterface);
		teleportation.setInternalInterface(internalInterface);
	}

	@Override
	public void beforeMobsim() {
		delegate.beforeMobsim();
		teleportation.beforeMobsim();
	}

	@Override
	public void afterMobsim() {
		delegate.afterMobsim();
		teleportation.afterMobsim();
	}

	@Override
	public boolean notifyWaitForPassengers(PassengerPickupActivity pickupActivity, MobsimDriverAgent driver,
			Id<Request> requestId) {
		return delegate.notifyWaitForPassengers(pickupActivity, driver, requestId);
	}

	@Override
	public boolean tryPickUpPassengers(PassengerPickupActivity pickupActivity, MobsimDriverAgent driver,
			Id<Request> requestId, double now) {
		return delegate.tryPickUpPassengers(pickupActivity, driver, requestId, now);
	}

	@Override
	public void dropOffPassengers(MobsimDriverAgent driver, Id<Request> requestId, double now) {
		delegate.dropOffPassengers(driver, requestId, now);
	}

	@Override
	public Map<Class<? extends org.matsim.api.core.v01.Message>, DSimComponentsMessageProcessor.MessageHandler> getMessageHandlers() {
		return delegate.getMessageHandlers();
	}

	@Override
	public double getEnginePriority() {
		return delegate.getEnginePriority();
	}

	@Override
	public double priority() {
		return delegate.priority();
	}
}
