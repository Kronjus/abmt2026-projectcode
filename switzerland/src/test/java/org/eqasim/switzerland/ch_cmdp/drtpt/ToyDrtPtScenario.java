package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Result;
import org.eqasim.switzerland.ch_cmdp.drtpt.DrtStopGenerator.Stop;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.Event;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtModule;
import org.matsim.contrib.dvrp.run.DvrpModule;
import org.matsim.contrib.dvrp.run.DvrpQSimComponents;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy.OverwriteFileSetting;
import org.matsim.core.controler.events.StartupEvent;
import org.matsim.core.controler.listener.StartupListener;
import org.matsim.core.events.handler.BasicEventHandler;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.AnalysisMainModeIdentifier;
import org.matsim.core.router.MainModeIdentifier;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import com.google.inject.Inject;

/**
 * A toy scenario for the mobsim tests of the DRT-in-PT extension, run through the real controller, the real DRT module and
 * the extension's modules: a road of 3 km (six links of 500 m), a train, four DRT stops, and agents that each make one trip
 * of 2.4 km along the road, which only a DRT leg over the synthetic lines serves in reasonable time. It runs here, locally,
 * in a few seconds; it is not a simulation of the real scenario.
 */
final class ToyDrtPtScenario {
	private ToyDrtPtScenario() {
	}

	/** What the run reports back. */
	static final class Outcome {
		final List<Event> events = new CopyOnWriteArrayList<>();
		/** The same events, by iteration. */
		final Map<Integer, List<Event>> eventsByIteration = new java.util.concurrent.ConcurrentHashMap<>();
		Class<?> mainModeIdentifierClass;
		Class<?> analysisMainModeIdentifierClass;
		Scenario scenario;
		Path output;
	}

	static final class Collector implements BasicEventHandler {
		private final List<Event> events;
		private final Map<Integer, List<Event>> byIteration;
		private volatile int iteration;

		Collector(List<Event> events, Map<Integer, List<Event>> byIteration) {
			this.events = events;
			this.byIteration = byIteration;
		}

		@Override
		public void reset(int iteration) {
			this.iteration = iteration;
		}

		@Override
		public void handleEvent(Event event) {
			events.add(event);
			byIteration.computeIfAbsent(iteration, k -> new CopyOnWriteArrayList<>()).add(event);
		}
	}

	static final class CaptureMainModeIdentifier implements StartupListener {
		private final Outcome outcome;
		@Inject
		MainModeIdentifier identifier;
		@Inject
		AnalysisMainModeIdentifier analysisIdentifier;

		CaptureMainModeIdentifier(Outcome outcome) {
			this.outcome = outcome;
		}

		@Override
		public void notifyStartup(StartupEvent event) {
			outcome.mainModeIdentifierClass = identifier.getClass();
			outcome.analysisMainModeIdentifierClass = analysisIdentifier.getClass();
		}
	}

	/** A road along x of 3000 m in six links of 500 m, both directions. */
	private static Network network() {
		Network network = NetworkUtils.createNetwork();
		Node[] nodes = new Node[7];
		for (int i = 0; i < nodes.length; i++) {
			nodes[i] = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + i), new Coord(500.0 * i, 0.0));
		}
		for (int i = 0; i < 6; i++) {
			for (int direction = 0; direction < 2; direction++) {
				Node from = direction == 0 ? nodes[i] : nodes[i + 1];
				Node to = direction == 0 ? nodes[i + 1] : nodes[i];
				Link link = NetworkUtils.createAndAddLink(network, Id.createLinkId((direction == 0 ? "f" : "b") + i), from,
						to, 500.0, 10.0, 3600.0, 1.0);
				link.setAllowedModes(Set.of("car", "pt"));
			}
		}
		return network;
	}

	private static TransitStopFacility facility(TransitScheduleFactory factory, String id, String name, double x, String link) {
		TransitStopFacility f = factory.createTransitStopFacility(Id.create(id, TransitStopFacility.class),
				new Coord(x, 0.0), false);
		f.setName(name);
		f.setLinkId(Id.createLinkId(link));
		return f;
	}

	/**
	 * @param agents    number of agents, one trip each, departing five minutes apart from 08:00
	 * @param vehicles  number of DRT vehicles at the station stop (capacity 4)
	 * @param maxWait_s maximum wait of the DRT, a small value forces rejections
	 */
	static Outcome run(Path dir, int agents, int vehicles, double maxWait_s) throws Exception {
		return run(dir, agents, vehicles, maxWait_s, true);
	}

	/** @param rejectionFallback false: the default MATSim behaviour, a rejected agent is stuck (the control run) */
	static Outcome run(Path dir, int agents, int vehicles, double maxWait_s, boolean rejectionFallback) throws Exception {
		return run(dir, agents, vehicles, maxWait_s, rejectionFallback, 0);
	}

	/**
	 * @param staleAgents the first agents come with a PT route on a line that is not in the mobsim schedule, like the
	 *                    population file with the removed lines 533 and 540
	 */
	static Outcome run(Path dir, int agents, int vehicles, double maxWait_s, boolean rejectionFallback, int staleAgents)
			throws Exception {
		return run(dir, agents, vehicles, maxWait_s, rejectionFallback, staleAgents, 0, false);
	}

	/**
	 * @param lastIteration last iteration, the run has lastIteration + 1 iterations
	 * @param replanning    true: ReRoute, ChangeSingleTripMode (pt, walk) and SelectExpBeta are active, as in a real run
	 */
	static Outcome run(Path dir, int agents, int vehicles, double maxWait_s, boolean rejectionFallback, int staleAgents,
			int lastIteration, boolean replanning) throws Exception {
		return run(dir, agents, vehicles, maxWait_s, rejectionFallback, staleAgents, lastIteration, replanning, c -> {
		});
	}

	/** @param drtPtSettings changes to the {@code drtPt} config group, applied after the defaults of the toy scenario */
	static Outcome run(Path dir, int agents, int vehicles, double maxWait_s, boolean rejectionFallback, int staleAgents,
			int lastIteration, boolean replanning, java.util.function.Consumer<DrtPtConfigGroup> drtPtSettings)
			throws Exception {
		Outcome outcome = new Outcome();

		Config config = ConfigUtils.createConfig(new DrtPtConfigGroup());
		config.controller().setOutputDirectory(dir.resolve("output").toString());
		config.controller().setOverwriteFileSetting(OverwriteFileSetting.deleteDirectoryIfExists);
		config.controller().setLastIteration(lastIteration);
		if (replanning) {
			for (var entry : List.of(Map.entry("ReRoute", 0.3), Map.entry("ChangeSingleTripMode", 0.4),
					Map.entry("SelectExpBeta", 0.3))) {
				var strategy = new org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings();
				strategy.setStrategyName(entry.getKey());
				strategy.setWeight(entry.getValue());
				config.replanning().addStrategySettings(strategy);
			}
			config.changeMode().setModes(new String[] { "pt", "walk" });
			config.replanning().setMaxAgentPlanMemorySize(3);
		} else {
			// several iterations with the same plans: the DRT demand stays the same, only the expectations change
			var keep = new org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings();
			keep.setStrategyName("KeepLastSelected");
			keep.setWeight(1.0);
			config.replanning().addStrategySettings(keep);
		}
		config.controller().setWriteEventsInterval(0);
		config.controller().setWritePlansInterval(0);
		config.controller().setCreateGraphs(false);
		config.controller().setDumpDataAtEnd(false);
		config.transit().setUseTransit(true);
		config.global().setNumberOfThreads(1);
		config.qsim().setNumberOfThreads(1);

		ScoringConfigGroup scoring = config.scoring();
		for (String mode : List.of("walk", "pt", "transit_walk", "car")) {
			scoring.getOrCreateModeParams(mode);
		}
		for (String type : List.of("home", "work")) {
			ScoringConfigGroup.ActivityParams params = new ScoringConfigGroup.ActivityParams(type);
			params.setTypicalDuration(8 * 3600.0);
			scoring.addActivityParams(params);
		}
		ScoringConfigGroup.ActivityParams interaction = new ScoringConfigGroup.ActivityParams("pt interaction");
		interaction.setScoringThisActivityAtAll(false);
		scoring.addActivityParams(interaction);

		Network network = network();
		Scenario scenario = ScenarioUtils.createScenario(config);
		scenario.getNetwork().getNodes();
		for (Node node : network.getNodes().values()) {
			scenario.getNetwork().addNode(scenario.getNetwork().getFactory().createNode(node.getId(), node.getCoord()));
		}
		for (Link link : network.getLinks().values()) {
			Link copy = scenario.getNetwork().getFactory().createLink(link.getId(),
					scenario.getNetwork().getNodes().get(link.getFromNode().getId()),
					scenario.getNetwork().getNodes().get(link.getToNode().getId()));
			copy.setLength(link.getLength());
			copy.setFreespeed(link.getFreespeed());
			copy.setCapacity(link.getCapacity());
			copy.setNumberOfLanes(1.0);
			copy.setAllowedModes(link.getAllowedModes());
			scenario.getNetwork().addLink(copy);
		}

		// --- the real schedule: one train, far from where the agents want to go
		TransitScheduleFactory factory = scenario.getTransitSchedule().getFactory();
		TransitStopFacility trainA = facility(factory, "8570514:train", "Avenches, gare (train)", 200.0, "f0");
		TransitStopFacility trainB = facility(factory, "8500000:far", "Payerne", 2900.0, "f5");
		scenario.getTransitSchedule().addStopFacility(trainA);
		scenario.getTransitSchedule().addStopFacility(trainB);
		VehicleType type = VehicleUtils.createVehicleType(Id.create("rail", VehicleType.class));
		type.setNetworkMode("pt");
		type.getCapacity().setSeats(200);
		type.getCapacity().setStandingRoom(200);
		scenario.getTransitVehicles().addVehicleType(type);
		Vehicle trainVehicle = scenario.getTransitVehicles().getFactory().createVehicle(Id.createVehicleId("v_train"), type);
		scenario.getTransitVehicles().addVehicle(trainVehicle);
		TransitLine train = factory.createTransitLine(Id.create("train", TransitLine.class));
		TransitRoute route = factory.createTransitRoute(Id.create("train_r", TransitRoute.class),
				RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId("f0"), List.of(Id.createLinkId("f1"),
						Id.createLinkId("f2"), Id.createLinkId("f3"), Id.createLinkId("f4")), Id.createLinkId("f5")),
				List.of(factory.createTransitRouteStop(trainA, 0, 0), factory.createTransitRouteStop(trainB, 600, 600)),
				"rail");
		Departure departure = factory.createDeparture(Id.create("train_d", Departure.class), 3 * 3600.0);
		departure.setVehicleId(trainVehicle.getId());
		route.addDeparture(departure);
		train.addRoute(route);
		scenario.getTransitSchedule().addTransitLine(train);

		// --- the DRT stops and the files of the extension
		Result stops = new Result();
		stops.stops.add(new Stop("8570514:drt0.link:f0", "Avenches, gare", new Coord(250, 0), Id.createLinkId("f0"),
				DrtStopGenerator.KIND_FORMER, DrtStopGroups.TOWN, List.of(), false));
		stops.stops.add(new Stop("8583517:drt1.link:f1", "DRT town 1", new Coord(750, 0), Id.createLinkId("f1"),
				DrtStopGenerator.KIND_INFILL, DrtStopGroups.TOWN, List.of(), false));
		stops.stops.add(new Stop("8583520:drt2.link:f3", "DRT town 2", new Coord(1750, 0), Id.createLinkId("f3"),
				DrtStopGenerator.KIND_INFILL, DrtStopGroups.TOWN, List.of(), false));
		stops.stops.add(new Stop("8583521:drt3.link:f5", "DRT corridor 3", new Coord(2750, 0), Id.createLinkId("f5"),
				DrtStopGenerator.KIND_INFILL, DrtStopGroups.CORRIDOR, List.of(), false));
		Path stopFile = dir.resolve("drt_stop_facilities.xml");
		GenerateDrtStops.writeFacilities(stopFile, stops);
		Path formerFile = dir.resolve("former_to_stop.csv");
		Files.writeString(formerFile, "formerStopFacilityId,stopFacilityId\n");
		Path transferFile = dir.resolve("removed_transfer_times.csv");
		Files.writeString(transferFile, "fromStopId,toStopId,seconds\n");

		Path fleetFile = dir.resolve("fleet.xml");
		PrepareDrtPtScenario.writeFleet(fleetFile, network, Id.createLinkId("f0"), vehicles, 4, 6 * 3600.0, 12 * 3600.0, "drtpt_");

		AdaptConfigForDrtPt.adapt(config, fleetFile.toString(), maxWait_s, 1.5, 600.0, 60.0);
		DrtPtConfigGroup drtPt = ConfigUtils.addOrGetModule(config, DrtPtConfigGroup.class);
		drtPt.stopFacilitiesPath = stopFile.toString();
		drtPt.formerToStopPath = formerFile.toString();
		drtPt.removedTransferTimesPath = transferFile.toString();
		drtPt.minPairDistance = 300.0;
		drtPtSettings.accept(drtPt);

		// --- six agents, one trip each, 2.4 km along the road: too far to walk
		for (int i = 0; i < agents; i++) {
			Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("agent" + i));
			Plan plan = PopulationUtils.createPlan(person);
			Activity home = PopulationUtils.createActivityFromCoordAndLinkId("home", new Coord(300 + 10 * i, 5.0),
					Id.createLinkId("f0"));
			home.setEndTime(8 * 3600.0 + 300.0 * i);
			Leg leg = PopulationUtils.createLeg("pt");
			TripStructureUtils.setRoutingMode(leg, "pt");
			if (i < staleAgents) {
				leg.setDepartureTime(home.getEndTime().seconds());
				leg.setRoute(new org.matsim.pt.routes.DefaultTransitPassengerRoute(Id.createLinkId("f0"),
						Id.createLinkId("f5"), Id.create("8570514:drt0.link:f0", TransitStopFacility.class),
						Id.create("8583520:drt2.link:f3", TransitStopFacility.class),
						Id.create("removed533", TransitLine.class), Id.create("removed533_r", TransitRoute.class)));
				leg.setTravelTime(1800.0);
			}
			Activity work = PopulationUtils.createActivityFromCoordAndLinkId("work", new Coord(2700 + 10 * i, 5.0),
					Id.createLinkId("f5"));
			plan.addActivity(home);
			plan.addLeg(leg);
			plan.addActivity(work);
			person.addPlan(plan);
			scenario.getPopulation().addPerson(person);
		}
		scenario.getPopulation().getFactory().getRouteFactories().setRouteFactory(DrtRoute.class, new DrtRouteFactory());

		Controler controler = new Controler(scenario);
		controler.addOverridingModule(new DvrpModule());
		controler.addOverridingModule(new MultiModeDrtModule());
		controler.configureQSimComponents(DvrpQSimComponents.activateAllModes(MultiModeDrtConfigGroup.get(config)));
		controler.addOverridingModule(new DrtPtModule());
		if (rejectionFallback) {
			controler.addOverridingQSimModule(new DrtPtQSimModule());
		}
		controler.addOverridingModule(new AbstractModule() {
			@Override
			public void install() {
				addEventHandlerBinding().toInstance(new Collector(outcome.events, outcome.eventsByIteration));
				addControlerListenerBinding().toInstance(new CaptureMainModeIdentifier(outcome));
			}
		});
		controler.run();
		outcome.scenario = scenario;
		outcome.output = dir.resolve("output");
		return outcome;
	}
}

