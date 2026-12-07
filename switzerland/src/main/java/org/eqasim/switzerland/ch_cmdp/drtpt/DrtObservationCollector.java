package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eqasim.switzerland.ch_cmdp.drtpt.PooledDrtEstimator.Observation;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;

/**
 * Turns the DRT passenger events of one iteration into the observations of the {@link PooledDrtEstimator} (spec 4.1),
 * one per request:
 * <ul>
 * <li>wait = pickup time - submission time, ride = dropoff time - pickup time, and the free-flow car time between the
 * two stop links;</li>
 * <li>stop pair from the request's from and to link (there is at most one DRT stop per link), origin group from the
 * origin stop, coarse period from the submission time;</li>
 * <li>a rejected request is an observation marked rejected (the estimator counts it as {@code maxWaitTime} when
 * {@code rejectedAsMaxWait}).</li>
 * </ul>
 * Requests that are neither rejected nor dropped off by the end of the day, and requests whose from or to link is not a
 * DRT stop, are left out and counted, so that a gap in the data is visible.
 */
public class DrtObservationCollector implements DrtRequestSubmittedEventHandler, PassengerPickedUpEventHandler,
		PassengerDroppedOffEventHandler, PassengerRequestRejectedEventHandler {

	/** Free-flow car time in seconds between two links. */
	public interface FreeFlow {
		double time_s(Id<Link> from, Id<Link> to);
	}

	private static final class Request_ {
		final double submitted;
		final Id<Link> from;
		final Id<Link> to;
		double pickedUp = Double.NaN;
		double droppedOff = Double.NaN;
		boolean rejected;

		Request_(double submitted, Id<Link> from, Id<Link> to) {
			this.submitted = submitted;
			this.from = from;
			this.to = to;
		}
	}

	private final String mode;
	private final DrtPtConfigGroup config;
	private final Map<Id<Link>, String> stopByLink;
	private final Map<Id<Link>, String> groupByLink;
	private final FreeFlow freeFlow;

	private final Map<Id<Request>, Request_> requests = new LinkedHashMap<>();

	public DrtObservationCollector(String mode, DrtPtConfigGroup config, Map<Id<Link>, String> stopByLink,
			Map<Id<Link>, String> groupByLink, FreeFlow freeFlow) {
		this.mode = mode;
		this.config = config;
		this.stopByLink = Map.copyOf(stopByLink);
		this.groupByLink = Map.copyOf(groupByLink);
		this.freeFlow = freeFlow;
	}

	@Override
	public void reset(int iteration) {
		requests.clear();
	}

	@Override
	public void handleEvent(DrtRequestSubmittedEvent event) {
		if (mode.equals(event.getMode())) {
			requests.put(event.getRequestId(), new Request_(event.getTime(), event.getFromLinkId(), event.getToLinkId()));
		}
	}

	@Override
	public void handleEvent(PassengerPickedUpEvent event) {
		Request_ request = mode.equals(event.getMode()) ? requests.get(event.getRequestId()) : null;
		if (request != null) {
			request.pickedUp = event.getTime();
		}
	}

	@Override
	public void handleEvent(PassengerDroppedOffEvent event) {
		Request_ request = mode.equals(event.getMode()) ? requests.get(event.getRequestId()) : null;
		if (request != null) {
			request.droppedOff = event.getTime();
		}
	}

	@Override
	public void handleEvent(PassengerRequestRejectedEvent event) {
		Request_ request = mode.equals(event.getMode()) ? requests.get(event.getRequestId()) : null;
		if (request != null) {
			request.rejected = true;
		}
	}

	private boolean atStops(Request_ r) {
		return stopByLink.containsKey(r.from) && stopByLink.containsKey(r.to);
	}

	private boolean complete(Request_ r) {
		return r.rejected || !Double.isNaN(r.droppedOff);
	}

	/** The observations of the requests seen since the last reset, in submission order. */
	public List<Observation> observations() {
		List<Observation> observations = new ArrayList<>();
		for (Request_ r : requests.values()) {
			if (!complete(r) || !atStops(r)) {
				continue;
			}
			double wait = r.rejected ? Double.NaN : r.pickedUp - r.submitted;
			double ride = r.rejected ? 0.0 : r.droppedOff - r.pickedUp;
			observations.add(new Observation(groupByLink.get(r.from), config.period(r.submitted),
					stopByLink.get(r.from), stopByLink.get(r.to), wait, ride, freeFlow.time_s(r.from, r.to), r.rejected));
		}
		return observations;
	}

	/** Requests that were neither rejected nor dropped off by the end of the day. */
	public int incompleteRequests() {
		return (int) requests.values().stream().filter(r -> !complete(r)).count();
	}

	/** Completed requests whose from or to link is not a DRT stop. */
	public int requestsOutsideStops() {
		return (int) requests.values().stream().filter(r -> complete(r) && !atStops(r)).count();
	}
}
