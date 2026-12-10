# Discovery notes: DRT as part of PT, Avenches lines 533 and 540

Status: discovery items 1-4, 6-10 of spec section 3 done (item 10, the rejection hook, is in section 14). Item 5 (SwissRailRaptor data rebuild) is still **TODO** and is the first thing to inspect for step 2. Items marked **TODO** still need checking before code is written.
Branch: `drt-implementation`. Entry point: `org.eqasim.switzerland.ch_cmdp.RunSimulation`.

## 1. Versions (differs from the spec's assumption)

- eqasim-java **2.0.0**, MATSim **2026.0** (`pom.xml`), not eqasim 1.5.0 / MATSim 15.0. Every **VERIFY** name in the spec must be checked against 2026.0.
- Concrete API changes already seen: DRT constraints now live in `DrtOptimizationConstraintsSetImpl` (via `addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet()`), not directly on `DrtConfigGroup`. Fleet loading uses `FleetReader(..., new IntegerLoadType("passengers"))`, so vehicles carry a load type.

## 2. DRT in eqasim (`core/.../simulation/modes/drt`)

- `utils/AdaptConfigForDrt.adapt(...)` builds the `MultiModeDrtConfigGroup` for each DRT mode: `ExtensiveInsertionSearchParams`, `stopDuration=15`, `maxWaitTime=600`, `alpha=1.5`, `beta=300`, plus `RebalancingParams` (PlusOne, 500 m grid). It also adds scoring `ModeParams(drtMode)`, sets the eqasim estimator and cost model for the mode, adds `DRT_WALK_CONSTRAINT`, and adds the drt mode to DMC `cachedModes`.
- **Conflict with the spec**: `adapt` registers `drt` as a mode-choice alternative (estimator, cost model, cachedModes, trip constraints). The spec says not to do that. We should not call `adapt` as is. Write a variant (or add a flag) that only sets up `MultiModeDrtConfigGroup`, the qsim settings and the scoring `ModeParams`.
- `adapt` also sets `qsim.startTime=0`, `endTime` (default 30:00:00) with `onlyUseStarttime`/`onlyUseEndtime`. These settings would change S0-style behaviour, so compare them with the current config first.
- `utils/CreateDrtVehicles` creates the fleet file (**TODO**: read its options: capacity, depot, service hours).
- Analysis: `analysis/passengers/PassengerAnalysisListener` and `PassengerTracker` write the passenger ride CSV; `analysis/utils/LinkFinder`. `DrtEventSequenceCollector` is **not in this repo but is in the MATSim DRT jar** (`org.matsim.contrib.drt.analysis.DrtEventSequenceCollector`, together with `DrtAnalysisControlerListener`), so the builder can reuse it as the spec suggests (**TODO**: read its API when writing the builder).
- `EqasimConfigurator` already registers `MultiModeDrtConfigGroup`, `MultiModeDrtModule` (activated only if the config group is present) and `DrtRouteFactory` (line ~310). So DRT is wired into the configurator; the `ch_cmdp` configurator inherits it.
- Corsica example: not in this repo (the `examples` module was deleted on this branch).

## 3. PT utility path

- `core/.../mode_choice/utilities/predictors/PtPredictor.java` classifies legs by mode in a `switch`: `walk`/`non_network_walk` is access/egress, `transit_walk` is waiting, `pt` casts `leg.getRoute()` to `TransitPassengerRoute`. **Any other mode throws `IllegalStateException("Unknown mode in PT trip")`**, so a `drt` leg inside a `pt` trip fails today. This is risk R5, confirmed.
- `PtVariables` has `inVehicleTime_min, waitingTime_min, accessEgressTime_min, numberOfLineSwitches, cost_MU, euclideanDistance_km`. `PtUtilityEstimator` uses `parameters.pt.*` coefficients.
- Switzerland does not use the core classes: it has `SwissPtRoutePredictor` / `SwissPtVariables` / `SwissPtLegVariables` and `SwissPtDetailedUtilityEstimator` in `ch_cmdp/mode_choice/utilities`, and its own cost models (`SwissPtDetailedCostModel`, pricing zones). **TODO**: read these. The DRT extension must go into the Swiss classes, and the pt cost model must also accept `drt` legs.

## 4. How `pt` is routed

- Config: `routingAlgorithmType=SwissRailRaptor`, `transitModes=pt`, `useIntermodalAccessEgress=false`, `useModeMappingForPassengers=false`.
- `PtRouteCacheModule` (ch_cmdp) binds the `pt` routing module to `CachingPtRoutingModule`, which wraps either `SwissRailRaptorRoutingModuleProvider` or the Rust router (`RustPtRoutingModuleProvider`). The cache is keyed by a `generation()`, validated for static timetable routing, and **off by default** (`--cache-pt-routes`). It is not used for S0 unless the run command enables it.
- `CachingPtRoutingModule` returns stored itineraries by re-timing them. For S1 the cache must stay off, or it must be invalidated at every iteration start (`PtRouteCache.invalidate()` exists).
- `RunSimulation` also installs: `MemoryEfficientRoutingModule`, `FloatTravelTimeModule`, `AnalysisOnlyScoringModule`, `MissingTripRoutingModule`, `SBBTransitModule` / `SBBTransitEngineQSimModule`, `SampledTransitDwellQSimModule`, `TruckRoutingModule`, `PTLinkVolumesModule`, `PTPassengerCountsModule`, DSim and Rust options. None of these has been tested together with DVRP/DRT.

## 5. SwissRailRaptor data and the per-iteration rebuild (**TODO**)

- Not yet inspected in the jar. Plan: override `SwissRailRaptorData` through a `Provider` reading a holder, rebuilt in an `IterationStartsListener`. Check how `SwissRailRaptorModule` binds `SwissRailRaptorData` (singleton) and what `RaptorStaticConfig` the Swiss config produces.
- The Rust router would need its own rebuild path. Simplest: disable it for S1.

## 6. Main mode and routing mode

- `EqasimComponentsModule` binds `MainModeIdentifier` to `RoutingModeMainModeIdentifier`, and `EqasimAnalysisModule` binds `AnalysisMainModeIdentifier` to the same class. Both read the **routing mode attribute** of the legs, not the leg mode. So a trip with only `drt` legs counts as `pt` as long as every leg keeps routing mode `pt` (R4 is manageable, but needs the test from spec step 3).

## 7. Scoring

- `AdaptConfigForDrt` adds `ModeParams(drt)`. `fribourg_config.xml` has no `drt` scoring params yet. The config has an activity type parameter set with `drt interaction` (line ~996), which is a leftover and not a mode parameter.
- `AnalysisOnlyScoringModule` is on by default in `RunSimulation` and skips scoring for "compatible QSim DMC configurations". **TODO**: check what it does if a leg mode is `drt`.

## 8. DVRP/DRT network handling (**TODO**)

- Config network modes today: `routing.networkModes = car,car_passenger,truck,bike`, `qsim.mainModes` includes `car` (and others). DRT needs `DvrpConfigGroup.networkModes` and `allowedModes` on links including `drt` or `car`. Copy the approach from `AdaptConfigForDrt` and check what it does to the link modes of the Fribourg network.
- **DSim does not support DVRP/DRT.** S1 must run with `controller.mobsim=qsim`.

## 9. Lines 533 and 540 in the schedule

Source: `data/Fribourg_10pct/fribourg_transit_schedule.xml.gz`.

| Spec name | Schedule line id | Routes | Departures/day | Service hours | Distinct stop facilities |
| --- | --- | --- | --- | --- | --- |
| 533 | `92-533-j26-1` | 11 | about 28 | 06:17 to 19:55 | 26 (13 stop names) |
| 540 | `96-239-j26-1` (name `540`) | 4 | 23 | 06:00 to 20:30 | 17 (12 stop names) |

- Line ids are **not** `533` / `540`; match on the `name` attribute, not the id.
- Stop facilities are **per link and per direction** (id pattern `8583521:0:10000.link:1774305`), so one stop name has up to 4 facilities (for example Avenches, plage). The spec's "same stop" logic must group facilities by the part of the id before `.link:` or by name.
- Line 533 stops: Oleyres collège, Oleyres Les Carrières, Avenches (Bois de Châtel, Joli-Val, Bibracte, Montmezard, Hôtel de Ville, EMS Marc-Aurèle, gare, Pré-Vert, route du Lac, plage, Collège Sous-Ville, Milavy).
- Line 540 stops: Cudrefin (camping, place de la Tour, Le Moulin), Champmartin, Chabrey village, Villars-le-Grand village, Avenches (Haras Fédéral, Le Paon, gare, Collège Sous-Ville).
- Shared between both lines: `8570514:0:10001.link:1379076` (Avenches, gare) and `8579799:0:10001.link:1379151` (Collège Sous-Ville).
- Stop coordinates of all of these (Cudrefin included) exist in the schedule. **TODO**: check population and activities there (R7).
- Total stops: about 30 names and about 42 facilities, so the ordered-pair count is roughly 600 to 900 if one facility per name is used, and much higher if facilities are not merged. Merge before building pairs.
- The other lines named in the spec still need a check: 535 (`96-234-j26-1`), 538 (`96-238-j26-1`), 544 (`92-544-j26-1`), 556 (`92-556-j26-1`), N14 (`92-N14-A-j26-1`) exist as expected.

## 10. Open items before coding

1. Read `SwissPtRoutePredictor`, `SwissPtDetailedUtilityEstimator`, the Swiss PT cost model and `CreateDrtVehicles`.
2. Inspect `SwissRailRaptorModule` / `SwissRailRaptorData` in the 2026.0 jar and the DVRP/DRT event classes.
3. Confirm a baseline S0 config runs with `--config:controller.mobsim qsim` and without DSim, Rust, cache and analysis-only scoring, so that S1 differs from S0 only by the DRT changes. The existing `output_basecase_60it` may have used different options (**TODO**: check `run_config.xml`).
4. Decisions D1 to D7 from the spec.

## 11. Decisions (now recorded in the spec itself, section 1 and section 8)

- **D1** Fleet: **3 vehicles**, 10% synthetic population stays as is (course requirement). No sweeps yet. For the report: 3 vehicles at 10% is about 30 vehicles at full scale, so waits, rejections and occupancy are an upper bound on service quality.
- **D3** Rejections: **teleport the rejected leg at a penalty (`drt_rejected`) and count rejections**; the rejection probability also enters the utility (spec 4.3).
- **D4** Train connections: **padding** (`garePaddingMinutes`, default 5).
- **D6** Scope: **S1 only**.
- Spec section 8 defaults (change only if the user says so): capacity 8, 30-minute bins, `lambdaMin` 0.2, `waitQuantile` 0.75, rejection penalty factor 2.0 and 600 s fixed (placeholders).
- All of these are parameters of `DrtPtConfigGroup` (module `drtPt`) or of the standard `multiModeDrt` module, none are hard-coded.

## 12. Implementation status (spec section 7 numbering)

| Step | State |
| --- | --- |
| 1. Prepare scenario | **Done and tested** (12 tests). `PrepareDrtPtScenario` writes the schedule without 533/540, the 3-vehicle fleet, `stop_groups.csv`. `DrtPtConfigGroup` holds every sweepable parameter. `AdaptConfigForDrtPt` sets up `multiModeDrt` (door2door, stopDuration 60, maxWait 900, alpha 1.5, beta 600, reject = true, ExtensiveInsertionSearch), scoring `drt` and `drt_rejected`, QSim, `onlyUseStarttime`. Run on Fribourg: `data/Fribourg_10pct/drt_s1_inputs/` + `fribourg_config_drt.xml`. See section 15 for the smoke run. Baseline files untouched. |
| 2. Static pseudo-schedule | Not started (needs discovery item 5 first) |
| 3. Leg rewrite | Not started |
| 4. One mobsim run | Not started |
| 5. Rejection fallback | Not started, hook found (section 14) |
| 6. eqasim utility (incl. expected rejection cost) | Not started |
| 7. Feedback loop (incl. rejection table) | Not started |
| 8. S1 run and analysis | Not started |

## 13. Design issues found that the spec does not cover

1. **Pricing of DRT legs.** `SwissPtRoutePredictor` only prices legs with a `TransitPassengerRoute` and silently skips others. After the leg rewrite a `drt` leg has a `DrtRoute`, so a DRT-only trip would cost 0 CHF while the bus trip it replaces had a fare. The spec says "no change to cost", which would make DRT unrealistically cheap. Needs a decision: price the rewritten leg as the synthetic leg's stop pair (recommended), or accept zero.
2. **Stop facilities are per link and direction**, so one stop name has up to 4 facilities (the 533 and 540 lines together: 26 + 17 facilities for about 30 names). Synthetic pairs must be built on merged stops (by name), otherwise the pair count explodes.
3. **S1 needs a plain QSim run**: DSim has no DVRP support, and the Rust router, PT cache and analysis-only scoring have never been run with DRT. S1 must switch these off, and S0 should be re-run with the same switches for a fair comparison (check `output_basecase_60it/run_config.xml` to see what S0 used).
4. `AdaptConfigForDrt.adapt` registers `drt` as a mode-choice alternative, which the spec forbids, so it cannot be reused unchanged.
5. `SwissPtDetailedUtilityEstimator` applies exponents and scaling to the PT time variables (`timeScale_min`, `*Exponent`), so "use the bus coefficients" for DRT time means the same transformed terms, not the plain linear ones.

## 14. Discovery task 10: rejection hook (MATSim DVRP/DRT 2026.0, read from the sources jars)

**Verdict: a clean hook exists, no need to fall back to "never reject".** It needs a custom QSim module, which is step 5.

How MATSim handles a rejection today:
- The DRT insertion code emits `PassengerRequestRejectedEvent` (`DefaultUnplannedRequestInserter`; request validation failures in `InternalPassengerHandling` also emit it and log "Agent will get stuck").
- `DefaultPassengerEngine` (`org.matsim.contrib.dvrp.passenger`, **final**, constructor package-private) listens to the event and queues it. In `doSimStep(time)` it handles events from earlier time steps only: it removes the request from `tracker.activePassengers`, and for each passenger calls `passenger.setStateToAbort(...)` and `internalInterface.arrangeNextAgentState(passenger)`. That is the stuck-and-abort. Unmatched events stay in its queue (harmless, small).
- The engine is installed by `PassengerEngineQSimModule.configureQSim()` with `addModalComponent(PassengerEngine.class, DefaultPassengerEngine.createProvider(mode))`. Other types exist: `WITH_PREBOOKING`, `TELEPORTING_SPEED_UP`, `TELEPORTING_ESTIMATION`.

How to teleport a passenger (pattern from `TeleportingPassengerEngine`, same package):
1. get the current leg with `WithinDayAgentUtils.getCurrentPlanElement(passenger)` (makes the plan modifiable),
2. `leg.setRoute(teleportedRoute)` with a route whose travel time is `rejectionTimeFactor * unsharedRideTime + rejectionFixedSeconds`,
3. `teleportationEngine.handleDeparture(now, passenger, fromLinkId)` with a `DefaultTeleportationEngine(scenario, eventsManager, false)` (public class in MATSim core).

Plan for step 5:
- A decorator `PassengerEngine` that wraps the default engine (provided through a QSim module added with `addOverridingQSimModule`, replacing the modal component). Before delegating `doSimStep`, it takes rejected requests from earlier time steps, removes them from `tracker.activePassengers` (so the default engine finds nothing and does not abort), teleports the passengers as above, counts the rejection per origin group, bin and distance class, and writes `drt_rejections_iter<k>.csv`.
- `PassengerEngine` extends `DistributedMobsimEngine` and `DistributedDepartureHandler`, so the decorator must delegate all of those methods.
- Open question for step 5: the departure event is already emitted with mode `drt`; the arrival event and the scoring take the leg mode. Decide whether to switch the leg mode to `drt_rejected` (needs `modeParams`, which `AdaptConfigForDrtPt` already adds) and check the resulting event stream.
- Acceptance (spec step 5): zero stuck-and-abort events caused by DRT, `drt_rejected` legs arrive at the destination, written counts equal the number of rejection events.

## 15. Smoke run of the S1 inputs (1 iteration, plain QSim): the data scenario does not run on this branch

Command: `RunSimulation --config-path fribourg_config_drt.xml --config:controller.lastIteration 0 --config:controller.outputDirectory drt_s1_smoke` from `data/Fribourg_10pct`. Each failure below also happens with the **unmodified baseline** `fribourg_config.xml` (checked for the first one; the others are in files shared with the baseline), so none is caused by the DRT changes. The scenario data (config, dated 23 Oct, mode parameters, dated 12 Oct) is older than the code (utility and config-group changes since then).

| # | Failure | Cause | Status |
| --- | --- | --- | --- |
| 1 | `agentAscsCalibration doesn't accept unknown parameters. Parameter activate` (same for `costCalibration`, `freespeedCalibration`, `subpopulationsCalibration`) | commit `32a9d1c` removed `activate` from the nested calibration groups | Worked around in the **generated** `fribourg_config_drt.xml` only (4 nested `activate` lines deleted). Baseline config untouched. |
| 2 | `DynAgents require ... onlyUseStarttime` | real DRT requirement | **Fixed in `AdaptConfigForDrtPt`** (with a test). |
| 3 | `storageCapFactor=0.1778 ... different from the flowCapFactor=0.1` | MATSim 2026.0 enforces equal factors; the tolerance has no config or CLI setter (`@StringSetter` commented out), only `GlobalConfigGroup.setRelativeToleranceForSampleSizeFactors` in code | Bypassed for the smoke run with `--config:qsim.storageCapacityFactor 0.1` (**changes the model**, so not a result). **Decision needed**, see below. |
| 4 | `Parameter pt.betaDestinationMediumService_u does not exist` (in `dmc_parameters.yml` and `calibrated_dmc_parameters.yml`) | commit `3a62a46` ("new utility (ovgk as number)") removed it; the yml files also lack the new PT quality terms (`betaHomePtQuality_u`, `betaDestinationPtQuality_u`, exponents) | **Not worked around.** Dropping the line would silently run the new utility with default values for the new terms, so S0 would not be reproduced. **Decision needed.** |

What did work in the smoke run: the S1 config loads with `drtPt`, `dvrp` and `multiModeDrt`; the prepared schedule and transit vehicles load; the DVRP global routing network builds (49817 links, 48644 after filtering). So the DRT module integrates with the `ch_cmdp` runner up to the point where the injector fails on item 4. The mobsim itself was **not reached**, so nothing is verified about stuck agents, scoring of `drt` legs or analysis-only scoring.

Consequence for the comparison: S0 (`output_basecase_60it`) was produced with an older build, so it is not comparable with an S1 run on this branch. A valid S0 needs a re-run on the same code, with a mode-parameter file that matches the current utility (recalibrated, or the parameters of the build that produced S0).

SwissRailRaptor note for step 2 (discovery item 5): the classes (`SwissRailRaptorData` etc.) are in the core `matsim-2026.0.jar`, not in `sbb-extensions`. Still to read: how `SwissRailRaptorModule` binds the data and `RaptorStaticConfig`.

## 16. Decisions of 2026-12-04 (second round) and what was done

### 16.1 Capacity factors (point 1): stopped, needs your decision
- Keep storageCapacityFactor 0.1778 (= 0.1^0.75) with flowCapacityFactor 0.1, identical in S0 and S1. **Not changed anywhere.**
- Where the check lives: **inside MATSim 2026.0**, `org.matsim.core.config.groups.GlobalConfigGroup.checkConsistency`. It requires `|storage - flow| / flow <= relativeToleranceForSampleSizeFactors`, default 0.0. It is not project code, so there is nothing of ours to replace.
- Sanctioned config option: **none**. The tolerance has no XML or command-line parameter (its `@StringSetter` is commented out in MATSim). The only way to set it is the public Java setter `config.global().setRelativeToleranceForSampleSizeFactors(double)`.
- Options (your call):
  1. Call that public setter from `SwitzerlandConfigurator.configure(config)` with a tolerance that admits 0.178 (at least 0.78), plus our own documented check in project code that enforces `storage ~ sampleSize^0.75` within a small tolerance. This is a use of MATSim's public API, not a patch of the library, but it is code, not config, which is why I stopped. Because the MATSim check compares with the flow factor, not with `sampleSize^0.75`, the library tolerance has to be loose and our own check carries the rule.
  2. Set storage = flow = 0.1 in the configs (rejected by you, would change the model).
  3. Stay on a MATSim version without this check (the old S0 was produced with `2026.0-2025w33`, CLAUDE.md still says that, `pom.xml` says `2026.0`).
- Until you choose, test runs use a **diagnostic copy of the runner in the scratchpad** (outside the repo) that calls the setter and leaves storage at 0.1778. Nothing in the repo has a bypass.

### 16.2 Mode parameters (point 2)
- Source: `calibrated_dmc_parameters.yml` (12 Oct). The old S0 logs (`run_60it.log`, `run_60it_rerun.log`) show that exactly these values were applied.
- Removed (the code no longer has them, commit 3a62a46): **four** parameters, not one: `pt.betaMediumService_u = 0.2224`, `pt.betaGoodService_u = 0.4275`, `pt.betaDestinationMediumService_u = -0.0029`, `pt.betaDestinationGoodService_u = -0.0032`.
- Added, explicitly neutral: `pt.betaHomePtQuality_u = 0`, `pt.betaDestinationPtQuality_u = 0`, `pt.homePtQualityExponent = 1`, `pt.destinationPtQualityExponent = 1`.
- **Caveat that matters for S0**: the four removed terms carried utility (+0.22 / +0.43 for PT when the home has medium / good service, small negatives for the destination). With them gone and the new terms at zero, the PT utility is **not** the old form. The replacement terms exist in the code but their betas were never calibrated. Expect PT mode shares to differ from the old S0, mainly where the service quality is good. This is exactly what the 3 percentage point check is for; if it fails, only the alternative-specific constants are to be calibrated (betas untouched), after telling you.
- All other mode parameters in the code that the file does not set default to 0.0 (neutral): `bike.betaAgeOver18_u_a`, `swissBike.betaStatedPreferenceRegion3_u`, `swissCar.betaStatedPreferenceRegion1_u` and `...Region3_u`, and the whole `drt.*` group.
- `cost_parameters.yml` is consistent with the code (no rejected keys).

### 16.3 Config migration (point 4)
- One documented step, `scripts/drtpt/migrate_fribourg_inputs.py`. It writes **copies**, the data files are untouched: `data/Fribourg_10pct/fribourg_config_s0.xml` and `data/Fribourg_10pct/migrated/calibrated_dmc_parameters.yml`.
- Config changes, nothing else (verified with `diff`): the four nested `activate` parameters of `agentAscsCalibration`, `costCalibration`, `freespeedCalibration` and `subpopulationsCalibration` (module `eqasim:networkCalibration`) are deleted, with their comment lines; `modeParametersPath` points to the migrated yml. Commit 32a9d1c moved activation to the module level, and the baseline config already has `activate=true`, `calibrate=""` there, so the nested ones were leftovers.
- `fribourg_config_s1.xml` is produced from `fribourg_config_s0.xml` by `AdaptConfigForDrtPt`. A semantic comparison of all parameters shows: nothing from S0 is missing in S1; the changed values are `qsim.startTime` and `qsim.simStarttimeInterpretation` (DVRP requirement) and the two transit file paths (prepared schedule and vehicles); the rest are additions of the modules `drtPt`, `dvrp`, `multiModeDrt` and default-valued parameters of `dsim` and `qsim`. Scoring `modeParams` for `drt` and `drt_rejected` are added (the scoring is analysis-only, so they do not drive mode choice).
- The Fribourg data did **not** have to be regenerated with the pipeline.

### 16.4 Pricing (point 3), done
- A `drt` leg inside a `pt` trip is priced as a PT stage between its boarding and alighting stop (`SwissPtRoutePredictor.drtStage`), grouped with the other legs of the journey by `SwissPtVariables.getPricingStrategy()`, so DRT plus train is one ticket and subscriptions apply as for PT (`SwissPtCostModel`).
- The stops travel on the leg as attributes (`DrtLegs`). The leg rewrite (step 3) must set them, and must give the `DrtRoute` the distance of the replaced PT leg (distance-based fares use `route.getDistance()`).
- `drtFareSurcharge` (CHF per DRT leg, default 0) in `DrtPtConfigGroup`: charged regardless of subscriptions, outside the maximum fare.
- Limitation: intermediate stops of the replaced bus line are unknown for a DRT leg, so zones visited only in between are not counted.
- Tests: `TestDrtLegPricing` (bus leg on 533 versus DRT leg between the same stops give identical stages, grouping and price, also for DRT plus train as one ticket), `TestSwissPtCostModelDrtSurcharge`.
- The spec text is updated (section 4.3 and decision D8).

### 16.5 Finding: unserved stops crash SwissRailRaptor
- The S1 smoke run failed in `SwissRailRaptorData.calculateRouteStopTransfers` (NullPointerException). Cause: 40 `minimalTransferTimes` relations in the schedule point at stops that only lines 533/540 served. SwissRailRaptor's stop index only has served stops, so the relation target has no route stops.
- Fix in `PrepareDrtPtScenario`: relations that touch a stop no remaining route serves are removed from the mobsim schedule and written to `removed_transfer_times.csv` (40 rows). The routing copy (step 2) must re-add them, because the synthetic lines serve these stops again. The spec text "keep those facilities so their ... RAPTOR transfers remain valid" holds for the facilities, but not for the transfer relations of the mobsim schedule.
- Test: `TestPrepareDrtPtScenario.raptorCannotBeBuiltBeforeButCanAfterTheRemoval` reproduces the failure and shows the fix.
- Step 2 note (discovery item 5): `SwissRailRaptorFactory` builds `SwissRailRaptorData` lazily from `scenario.getTransitSchedule()` and invalidates on `TransitScheduleChangedEvent`. The routing copy can be built with `SwissRailRaptorData.create(schedule + synthetic lines, vehicles, RaptorUtils.createStaticConfig(config), network, occupancyData)` and handed to our own provider of `SwissRailRaptor` / `TransitRouter`.

## 17. One-iteration S1 run reaches and completes the mobsim (2026-12-04)

Run: `fribourg_config_s1.xml` (migrated S0 config + DRT), prepared schedule without 533/540, 3 DRT vehicles, plain QSim, one iteration, storage factor left at 0.1778 (diagnostic runner in the scratchpad, see 16.1). Java exit code 0, output in `data/Fribourg_10pct/drt_s1_smoke` (not a result, just a smoke test).

- The migrated configuration and mode parameters load; the DVRP network is built; the iteration runs to the end and the DRT analysis files are written.
- DRT fleet: 3 vehicles, total service duration 160920 s = 3 x 53640 s (06:00 to 20:54), as prepared.
- DRT rides: **0**, which is expected: there are no synthetic lines yet, so no agent is routed through DRT (steps 2 and 3).
- Log errors are harmless: a freight driver's last activity end time (a message that is not related to DRT), and the missing `output_drt_rejections_perTimeBin_drt.csv` because there were no rejections. The DRT config logs a warning that `qsim.endTime` should be set when postponed request rejection is used (not relevant while rejections are immediate).
- Not yet verified: stuck-and-abort counts, behaviour of `drt` legs in plans (none exist yet), the analysis-only scoring with `drt` legs, and the iteration time.

Status of the steps (spec section 7): step 1 done and tested, plus pricing (point 3), migration (point 4), mode parameter migration (point 2, S0 re-run pending your go). Steps 2 to 8 not started.

## 18. DRT stops generated like the Uvrier pilot (step 1, task of 2026-12-04)

Tool: `GenerateDrtStops` (logic in `DrtStopGenerator`), parameters in `DrtPtConfigGroup`, tests `TestDrtStopGenerator` (12 tests). Outputs in `data/Fribourg_10pct/drt_s1_inputs/drt_stops/` (default) and `drt_stops_alt_all_schools/` (variant). S0 inputs untouched. Map: `drt_stops.gpkg`, EPSG:2056, layers `stops`, `eligible_links`, `homes`, `homes_uncovered`, `former_stops`.

### 18.1 What was found
- **Former stops**: 43 facilities of lines 533 and 540, merged by name into **22 anchors**; all 22 placed. The representative facility of an anchor is the one nearest to the centroid; one stop per anchor even though the bus had one facility per direction.
- **Schools**: 30 education facilities in the catchment, forming 20 sites (150 m). 14 of the 20 sites are a single facility, which looks like small institutions, not key schools. Default `educationMinFacilities = 2`: 4 sites, 2 of them get their own stop (the other 2 are within 75 m of an anchor). Variant with 1: 17 school stops.
- **Shopping**: **not identifiable**. The facilities have no names or sizes, "shop" is an option of almost every facility. No shopping anchors were added.
- **Network**: 498 eligible links (car, depot component, <= 30 km/h, inside a radius); 0 skipped because of the connectivity rule (the Avenches area is one connected component).
- **Homes**: 767 home facilities of the 10% sample within the window around the centres (the scenario has no building layer, so the sample homes are the residential locations). 252 in the town zone, 78 in the corridor cores, 437 outside every radius (not covered by design, no stops on fast roads between villages).

### 18.2 Results
| | default (schools >= 2 facilities) | variant (all school sites) |
| --- | --- | --- |
| stops | **80** (town 53, corridor 27) | 88 (town 59, corridor 29) |
| by kind | 22 former, 2 school, 56 infill | 22 former, 17 school, 49 infill |
| spacing to nearest stop, infill | min 82, median 175, p90 268, max 490 m | min 82, median 158, p90 260, max 422 m |
| town homes within 150 m (beeline) | **92.5%** (233 of 252) | 92.5% |
| corridor homes within 150 m | 96.2% (75 of 78) | 96.2% |
| town beeline distance mean / max | 96 / 962 m | 92 / 962 m |
| town estimated walking distance mean / max | 150 / 1280 m | 147 / 1280 m |
| homes within 195 m walking (150 m x 1.3 beeline factor) | town 74.2%, corridor 89.7% | 73.4%, 89.7% |
- Verified independently with a Python script from the written files and the raw network: one stop per link, all on car links of the depot's component, infill links at most 30 km/h, minimum distance between any two stops 80 m, coverage 92.5% and 96.2%.
- Walking distance is an estimate over the road graph (home to the ends of its link, then along the roads to the stop), a conservative upper bound; it is longer than the beeline because the stop sits at the link midpoint.
- **Uncovered homes** (22 of 330 in town and corridor): 19 in town, 3 in the corridor. Mostly single homes at the edge of the radius. One cluster of **11 homes at (2568134, 1190809)**, 171 m from the nearest stop: all roads around it are 50 km/h, so the 30 km/h rule excludes them. This is a rule consequence, not a bug. Allowing 50 km/h links in the coverage-repair step inside the town would close it (**decision needed**, a new parameter).

### 18.3 Pipeline consequences (measured)
- **Synthetic lines (default, 80 stops)**: 6,320 ordered pairs, **6,074 above 300 m** = 6,074 lines/routes, **546,660 departures per day** at the prior wait of 5 min (headway 10 min, service 06:00 to 20:54). Variant with 88 stops: 7,364 lines, 662,760 departures. The base schedule has 173 lines and 9,555 departures, so the synthetic one is **57 times** larger.
- **RAPTOR rebuild per iteration** (scratch measurement of `SwissRailRaptorData.create` on base + synthetic): **3.6 s**, about 224 MB heap with the whole scenario loaded (base only: 0.5 s, 48 MB). Query cost: **0.9 ms** per query against 0.1 ms for the base schedule (400 random queries between sample homes near the DRT stops; 347 routes found, 344 of them through a synthetic line). Both are small against the 62 s of an iteration. Not measured: memory of the Rust router path (to be switched off) and the cost with many threads.
- **Access/egress**: `transitRouter.searchRadius` 400 m (+ `extensionRadius` 400 m), `maxBeelineWalkConnectionDistance` 300 m, walk 1.3 m/s with beeline factor 1.3. At about 150 m spacing an agent has about ten DRT stops within the radius, so **no change is needed**.
- **Transfers**: the 40 relations removed in step 1 are re-added in the routing copy, mapped through `former_to_stop.csv` (both ends must be served by a synthetic line, drop duplicates).
- **Fare zones**: DRT stop ids are `<UIC>:drt<n>.link:<link>` where the UIC is that of the anchor (or the nearest anchor for infill and school stops), because the fare zone lookup uses the first token of the id. Do not rename them.
- **Sparse data, the fallback levels do not carry the estimates at this demand.** In the old S0 only **61 sample legs per day** used 533 (38) and 540 (23), on 43 distinct stop pairs (13 pairs with 2 or more legs). Expected observations per day: (pair, bin) 61 / (6,074 x 30 bins) = 0.0003; (origin group, distance class, bin) 61 / (2 x 3 x 30) = 0.34; (all pairs, bin) 61 / 30 = 2.0. With `minObs = 3` and 30-minute bins the levels 1 to 4 are almost never reached, so W, T and r would stay at the prior and the feedback loop would not do anything. The spec now says this and proposes: add the levels "origin group, all bins" (about 30 per day) and "all pairs, all bins" (about 61), and pool the last K iterations (K about 10). **Decision needed before step 7**; the fallback shares are logged per iteration as specified, which makes it visible.
- Demand in S1 will not equal the 61 legs of S0 (DRT is more flexible and has more stops), so these numbers are a lower bound.

### 18.4 Files that changed or were added by this task
`DrtStopGenerator`, `DrtStopGroups`, `GenerateDrtStops`, `TestDrtStopGenerator`; `DrtPtConfigGroup` (stop parameters, `educationMinFacilities`, `stopFacilitiesPath`, `formerToStopPath`, `removedTransferTimesPath`); `AdaptConfigForDrtPt` (options for the three paths); `PrepareDrtPtScenario` (its by-name grouping is now `former_stops_by_name.csv`, superseded by the location-based `stop_groups.csv`). `fribourg_config_s1.xml` points at the generated stop files. Spec sections 4.0, 4.1, 7 and decision D10 updated.

## 19. Third round (2026-12-04): decisions and what was done

### 19.1 Capacity factors: decided and implemented (supersedes 16.1)
- Option 1 confirmed. `SwitzerlandConfigurator.applySampleSizeRule(config)`, called by `RunSimulation` and `RunVDFSimulation` **after** the command line options: (1) enforces our rule, flow factor = sampleSize and storage factor = sampleSize^0.75, each within 1%, and fails with a clear message otherwise (storage 0.1 is therefore rejected on purpose); (2) sets `global.relativeToleranceForSampleSizeFactors` to exactly what the configured factors need (0.78 for 0.1778 against 0.1), so MATSim's own check stays active with the smallest allowance that admits our rule.
- S0 and S1 use the identical value (0.1778279410038923, from the S0 config). Test `TestSampleSizeRule` (6 tests), including that MATSim 2026.0 rejects the 0.1778 / 0.1 combination without the rule.
- The test-only bypasses are gone: the scratchpad diagnostic runner is no longer used, and the real `RunSimulation` ran one S1 iteration with storage 0.1778 (`output_config.xml` confirms) and exit code 0.

### 19.2 DRT stops: coverage of non-home destinations, repair pass (points 1 and 2)
- **Schools**: default kept (2 school stops, `educationMinFacilities = 2`); the all-schools variant was deleted.
- **Repair pass (new)**: uncovered clusters of at least 5 homes in the town (`repairMinClusterHomes`, `clusterRadius` 300 m) may get a stop on links up to 50 km/h (`repairMaxSpeedKmh`); such stops have `needs_marking = true` in `drt_stops.csv`, in the facility attributes and in the map layer `stops`. Infill stays on links up to 30 km/h. Result on Fribourg: **1 stop needs marking** (it serves the 11-home cluster at (2568134, 1190809)). Total **81 stops** (town 54, corridor 27: 22 former, 2 school, 57 infill), town coverage **96.8%** (was 92.5%), corridor 96.2%, 6,232 synthetic lines, 560,880 departures per day at the prior. Tests: 15 in `TestDrtStopGenerator` (spurs with 6 and 3 homes: the 6 get a marked stop, the 3 stay uncovered, the corridor is never repaired).
- **Coverage of non-home activity locations** (`scripts/drtpt/activity_coverage.py`, reads the centres, radii and coverage radius from the S1 config; the locations are the facilities visited in the plans of the 10% sample; no anchors were added). `drt_s1_inputs/drt_stops/activity_coverage.txt` and `activity_coverage_uncovered.csv`:

| type | zone | locations | covered | visits covered |
| --- | --- | --- | --- | --- |
| education | town / corridor | 7 / 1 | 100% / 100% | 100% / 100% |
| shop | town / corridor | 32 / 5 | 84.4% / 60.0% | 83.7% / 37.0% |
| leisure | town / corridor | 32 / 7 | 75.0% / 57.1% | 81.4% / 79.1% |
| work | town / corridor | 165 / 7 | 67.3% / 85.7% | 49.9% / 81.8% |
| other | town / corridor | 134 / 43 | 69.4% / 86.0% | 68.6% / 87.3% |

  120 uncovered locations, 101 of them in 14 clusters of at least 3 locations. The largest: (2569671, 1193062) 22 locations (15 work, 6 other, 1 shop), 60 visits, 160 to 299 m from a stop, just north of the station; (2567915, 1191651) 15 locations, 69 visits, 480 to 721 m (west of the town); (2570288, 1194915) 8 locations; (2568250, 1200274) 8 locations in the corridor (Cudrefin side), 150 to 170 m; (2570700, 1193516) 6 locations with 72 visits at 335 m. Work and other destinations are the weak spot because the infill follows homes. Decision on anchors pending.

### 19.3 Mode parameters: the new PT quality terms (point 5)
- **What they represent**: the ÖV-Güteklasse (public transport service quality class) of the home (person attribute `ovgk`) and of the destination (activity attribute `ovgk`), as a number: A = 0, B = 1, C = 2, D = 3, E, F or missing = 4 (`Utils.getPtQuality`). The utility terms are `betaHomePtQuality_u * q^homePtQualityExponent` and `betaDestinationPtQuality_u * q^destinationPtQualityExponent` (zero for class A). Because class A is the reference, a worse class lowers the PT utility, so the betas are expected to be negative.
- **What the old terms were** (commit 3a62a46 removed them): two dummies each for the home and the destination. Good service = class A or B, medium = C or D, everything else (E, F, none) was the reference. Calibrated values: home good +0.4275, home medium +0.2224, destination good -0.0032, destination medium -0.0029. The code defaults had been 0.5578 and 0.1485 for the home.
- **Do the old values map onto the new ones?** Not exactly, only approximately. Relative to class A the old home effect was: A 0, B 0, C -0.205, D -0.205, E -0.4275 (the old reference E was 0, so the old values are 0.4275 higher everywhere). A linear form (exponent 1) fitted to these five points by least squares gives about **beta = -0.106** (A 0, B -0.11, C -0.21, D -0.32, E -0.42), which reproduces E and the C/D level reasonably but not the step at B. The level shift of 0.4275 would have to go into the PT constant or the other modes' constants. The destination terms are negligible (-0.003) and could stay at zero. This is a sketch for the report, **not applied**: we keep the neutral zeros and your 3 percentage point check decides.
- **Does the repo ship parameters for them?** No. The only values are the defaults of 0.0 and exponents of 1.0 in `SwissCmdpModeParameters.buildDefault` (the test parameter file `params.yml` has none; `TestCmdpCalibrationExport` sets an exponent of 0). The terms are meant to be calibrated by the CMDP optimizer (`CmdpCalibrationVariables` exports `homePtQuality` and `destinationPtQuality` as ordinals for that), and no calibrated run is in the repo. So the value of the old S0 for these terms cannot be recovered from the repo; it needs a calibration or the decision above.

### 19.4 Pooled estimation (point 3), spec decision D11
- `PooledDrtEstimator` (pure logic, 11 tests): W and r by origin group x 4 coarse periods from the raw observations of the last `poolIterations` = 10 iterations (nearest-rank quantile 0.75, or the mean); pair level only when its pooled `nObs >= minObs`; levels 1 pair and period, 2 group and period, 3 group, 4 all, 5 prior; T = pair free-flow time x the observed ratio pooled by group and period (prior `detourFactor`); **no second smoothing**. Rejections count as `maxWaitTime` waits when `rejectedAsMaxWait`. The distance classes of r and the 30-minute bins and `lambdaMin` are gone (config parameters removed, spec updated).
- Logged per iteration (`appendConvergence`, `writeCells`): queries per level for W and r, pooled requests and iterations, mean absolute change of W (seconds) and r, and the number of oscillating cells (last four changes alternate in sign and each exceeds 5% of W). **Not yet wired to the mobsim events** (that is step 7), so there is no W trace to report yet; I will say if W oscillates once the loop runs.
- Periods: `PrepareDrtPtScenario` derives them as quartiles of the departures of the removed lines (`service_periods.csv`, config `drtPt.periodBoundaries = 34200,48600,63000`): 06:00 to 09:30, 09:30 to 13:30, 13:30 to 17:30, 17:30 to 20:54, with 13, 12, 14 and 13 departures.

### 19.5 Utilisation diagnostic (point 4)
- `DrtUtilisationHandler` + `DrtPtModule` (active when the config has `drtPt`), written to `drt_utilisation.csv` per iteration: requests (accepted, rejected), rides, vehicles, service hours, occupied hours, vehicle utilisation, mean occupancy while occupied, committed share, **idle share** (service time without an assigned, unfinished passenger), requests per vehicle, mean wait. 8 tests with a worked pooled example.
- First S1 smoke run (iteration 0, no synthetic lines yet): 0 requests, idle share 1.000, 44.7 service hours (3 vehicles). The meaningful report comes after the first S1 run with DRT in the routing.

### 19.6 Steps 2 and 3
- **Step 2 (static pseudo schedule)**: `SyntheticScheduleBuilder` builds the routing copy (base schedule + one two-stop line per ordered pair above `minPairDistance`, headway 2W per period, T from the free-flow time times the detour factor, `garePaddingMinutes` for legs that end at the station, transfer relations of step 1 mapped to the DRT stops and re-added), with its own vehicle container; the mobsim schedule and its vehicles are never touched. `FreeFlowTimes` gives free-flow time and distance on the car network. Decisions: the synthetic transport mode is `bus` (`syntheticTransportMode`) so that RAPTOR applies the bus transfer penalties (an unknown mode would get 0); every pair has a fixed phase (hash of its id) so departures are not synchronised like a clock-face timetable. 8 tests: the lines per pair, headway and period counts, ride time and padding, base untouched, transfers re-added, RAPTOR routes between two stops through a `drtsyn_` line and not without them.
- **Step 3 (leg rewrite)**: `DrtLegRewriter` replaces every leg on a `drtsyn_` route by a `drt` leg with a `DrtRoute` between the stop links (`RouteCreator` injected: the DRT mode's `DrtRouteCreator` in production), keeps walk legs and interaction activities, stores the stops on the leg (`DrtLegs`), sets the distance if the creator gave none, counts consecutive synthetic legs. 8 tests, including the risk R4 case (a drt-only trip is a `pt` trip for `RoutingModeMainModeIdentifier` once the routing mode is set on every leg, which the trip router does). The routing mode setting by the real `TripRouter` is assumed, to be confirmed in the mobsim run of step 4.
- **Not done yet**: the Guice wiring (a `SwissRailRaptorFactory` subclass that builds from the routing copy at iteration start, the `pt` routing module wrapped with the rewriter, the DRT mode's route creator), then step 4 (mobsim with a handful of agents), 5 (rejection fallback), 6 (utility with the expected rejection cost), 7 (feedback loop with the estimator) and 8 (S1 run and analysis).

## 20. Fourth round (2026-12-04): destination anchors, S0 variants, wiring, step 4

### 20.1 Destination anchors (supersedes the stop counts of 19.2)
- **Rule** (`DrtStopGenerator.addDestinationStops`, parameters `destinationMinLocations` 3 and `destinationMinVisits` 20): uncovered destinations (non-home activity locations of the 10% sample with their plan visits) are grouped within 300 m; a cluster qualifies with at least 3 locations **or** at least 20 visits (proposed default: one visit is about ten real activities, so 20 visits is about 200 activities a day; every cluster of 3 locations qualifies anyway). Clusters are served in the order of their visits, on the eligible link (<= 30 km/h, car, depot component) that reaches the most visits and at least one location of the cluster; a town cluster that only roads up to 50 km/h reach may use the repair rule with `needs_marking = true`. The cap is `maxStops` = 100: the generator does not stop at the cap, the tool writes everything and exits with code 2 if there are more, so the real need is reported.
- **Bug found by the tests**: the first version accepted any link that reached any uncovered destination, so for a cluster that no slow link reaches it placed a stop for an unrelated, non-qualifying destination instead of using the 50 km/h rule. Fixed (a candidate must reach a location of the cluster being served); the test covers it.
- **Result on Fribourg** (433 destination locations in the catchment): **94 stops** (town 66, corridor 28; 22 former, 2 school, 57 infill, 13 destination), under the cap. **4 stops need marking** (1 from the home repair pass, 3 destination stops). 5 destination clusters could not be served (no eligible link within reach). Town homes within 150 m: **97.2%** (245 of 252; 244 before the destination step, 233 before the home repair pass), corridor 96.2%.
- **Coverage per activity type** (locations within 150 m of a stop, share of visits in brackets); before the destination step in 19.2:

| type | zone | locations covered now | visits covered now | before (locations) |
| --- | --- | --- | --- | --- |
| education | town / corridor | 100% / 100% | 100% / 100% | 100% / 100% |
| shop | town / corridor | 90.6% / 80.0% | 85.6% / 92.3% | 84.4% / 60.0% |
| leisure | town / corridor | 90.6% / 57.1% | 88.7% / 78.5% | 75.0% / 57.1% |
| work | town / corridor | 88.5% / 85.7% | 83.4% / 81.8% | 67.3% / 85.7% |
| other | town / corridor | 83.6% / 90.7% | 83.6% / 90.7% | 69.4% / 86.0% |

- **Pipeline consequences** (measured with a scratch program on the prepared schedule): 94 stops give 8,742 ordered pairs, **8,454 synthetic lines** and **760,860 departures per day** at the prior (80 times the 9,555 departures of the base schedule). The RAPTOR data build takes **6.8 s** and about **304 MB** heap with the whole scenario loaded (80 stops: 3.6 s, 224 MB), a routing query **1.5 ms** (80 stops: 0.9 ms, base schedule: 0.3 ms). Acceptable against an iteration of about 62 s. The map `drt_stops.gpkg` has the new layer `destinations` (type, visits, nearest stop, covered) and the `needs_marking` attribute on `stops`.

### 20.2 PT quality terms: two S0 variants prepared, not launched
- **Fit** (`scripts/drtpt/fit_pt_quality.py`, unweighted least squares over the five classes of each end, exponent free in [0.5, 3], level constant per end; the PT constant is the sum of the levels). Home: beta = -0.04904, exponent 1.55, level 0.43642. Residuals (fitted minus old) per class: A +0.0089, B -0.0401, C +0.0704, D -0.0552, E +0.0160. Destination: the old effects are about -0.003, so the fit is immaterial (beta 0.000048, exponent 3.0 at the bound, level -0.0034, residuals at most 0.0008). PT constant (`pt.alpha_u`) = 0.433014 (the old value was 0.0). Largest deviation over all 25 combinations of home and destination class: 0.0712 utility units. An unbounded exponent made the destination fit run to the edge with beta 0, hence the bound.
- **Variants** (`scripts/drtpt/make_s0_variants.py`), both only through config parameters: `fribourg_config_s0a.xml` with `migrated/calibrated_dmc_parameters_s0a.yml` (new terms 0, alpha 0) and `fribourg_config_s0b.xml` with `..._s0b.yml` (the fitted terms and alpha). The two configs differ only in `modeParametersPath`; both have the seed 518745 and the capacity factors of 19.1. Comparison tool: `scripts/drtpt/compare_runs.py` (shares per main mode, person-km, deviation in percentage points, flags above 3 pp). Reference shares of the old S0 (trips of the last iteration, 184,341 trips): car 43.79%, car passenger 11.92%, pt 8.77%, walk 17.75%, bike 2.04%.
- **Does course or assignment material say how baseline parameters should be set?** No such text is in the repo. The only guidance is `docs/cmdp_optimizer_calibration.md`: the mode parameters are calibrated by the external CMDP optimizer (`EqasimParametersCalibration`, pinned commit) against mode-share targets (`global_target_mode_shares.csv`: bike 8.31%, car 41.48%, car passenger 9.22%, pt 15.2%, walk 25.79%). It also records a precedent for what we did: the Lausanne validation converts "the scenario's legacy parameter file ... by removing names that no longer exist, leaving the original files untouched". The only mention of the course in the project files is the requirement to keep the 10% population (spec D1).
- **Launch** (superseded by section 21: all runs happen on Euler, started by the user, scripts in `scripts/euler/`; an earlier local attempt was wrong and was removed). Original text: there was no SLURM tooling in the repo and `sbatch` is not available here. Euler's host key is in the known hosts, but the user name, the remote project folder, the Java module and the SLURM account are not known, so a job template was written with those as placeholders (replaced by `scripts/euler/`). The old S0 re-run log of 20 November stopped at iteration 44 with exit code 127 (not a complete run); the output `output_basecase_60it` did run all 60 iterations. Runs of the old S0 were started with only `--config-path`, `--config:controller.lastIteration 60` and `--config:controller.outputDirectory`.

### 20.3 TestMobisWalkTravelTime on an untouched copy
- A clone of the branch at commit 8dc5c02 in a short path (974 of 974 tracked files present, nothing modified) fails `TestMobisWalkTravelTime.matchesOriginalPythonEvaluator` in the same way (line 31, "expected IllegalArgumentException to be thrown, but nothing was thrown"). It is pre-existing and unrelated to the DRT work. (A first attempt in a deeply nested temp folder did not compile: Windows' 260 character path limit made git drop files; the clone has to be in a short path, or with `core.longpaths`.)

### 20.4 Wiring and step 4
- **Wiring** (`DrtPtModule`): `DrtPtRoutingData` (eager singleton: reads the DRT stops, the former-to-stop map and the removed transfers; adds the **facilities** of the DRT stops, never a line, to the schedule of the mobsim because the fare and the utility look the stops up there; builds the routing copy and the SwissRailRaptor data at the start of every iteration and hands it over atomically; writes `drt_routing_rebuild.csv` with lines, departures, build seconds and heap), `DrtPtRaptorFactory` (a `SwissRailRaptorFactory` that builds the router from that data), the `pt` routing module wrapped by `DrtLegRewriter` (with the DRT mode's own `RouteCreator` and the DRT network, not the full network: DVRP routes on a filtered copy with its own node objects), and `MainModeIdentifier` bound to `RoutingModeMainModeIdentifier`. MATSim requires explicit bindings, hence the explicit `SwissRailRaptorRoutingModuleProvider`.
- **R4 confirmed as a real risk and fixed**: eqasim registers the routing-mode identifier first and the DRT module's `MultiModeDrtMainModeIdentifier` later, and later overriding modules win, so a trip made only of `drt` legs would have been classified as `drt`. `DrtPtModule` is registered after the DRT module and binds the routing-mode identifier again.
- **Deterministic phase**: the phase of the departures of a pair is drawn from a generator seeded with the pair id and the period (`SyntheticScheduleBuilder.phase`); two builds are identical (test).
- **Tests**: `TestDrtLegRewriter` now also uses a real `TripRouter`: every leg of a trip with a rewritten drt leg carries the routing mode `pt`, in a mixed trip, a drt-only trip and a trip with two drt legs.
- **Step 4 acceptance test** (`TestDrtPtMobsim`, real controller, real DRT module, `DrtPtModule`, a road of 3 km, a train, 4 DRT stops, 2 vehicles of capacity 4, 6 agents with one 2.4 km trip each): all six trips were routed over synthetic lines and rewritten to drt legs; the events show 6 requests, 6 scheduled, 0 rejected, 6 pick-ups and 6 drop-offs; no `TransitDriverStarts` for a `drtsyn_` route (the mobsim never saw one); no stuck agents; every leg of every trip with a drt leg has the routing mode `pt` and the main mode of the trip is `pt`; the `MainModeIdentifier` injected in the running simulation is `RoutingModeMainModeIdentifier`. Utilisation row (`drt_utilisation.csv`): 6 requests, 6 rides, 2 vehicles, 12.0 service hours, 0.284 occupied hours, vehicle utilisation 2.4%, mean occupancy 1.5 passengers, committed share 4.7%, **idle share 95.3%**, 3.0 requests per vehicle, mean wait 229 s. This is the toy scenario, not Fribourg.

### 20.5 What is still open before an S1 run on Fribourg
1. **`PtPredictor` (core) throws on a `drt` leg** ("Unknown mode in PT trip"), so mode choice would crash the first time it evaluates a PT alternative that contains a DRT leg (step 6: utility with the expected rejection cost, and `drtConstant`, `drtWaitMultiplier`).
2. **The initial plans of Fribourg** still contain `pt` legs whose routes use the removed lines 533 and 540 (61 legs a day in the sample). They must be rerouted at the start (the trips with such legs need their routes dropped, so that the missing-trip routing of the runner routes them over the synthetic lines).
3. Step 5 (rejection fallback), step 7 (feedback loop with `PooledDrtEstimator` fed by the events), step 8 (S1 run). The S0 variants are prepared, not run.

## 21. Fifth round (2026-12-04): Euler tooling, steps 6, 5, 3c, 3d

**Rule from the user**: no simulation runs locally. S0 and S1 run on Euler, started by the user. Locally only build, unit tests and the toy scenario. An earlier local S0 launch was a mistake: all processes were stopped and the outputs deleted. **Disclosure**: that attempt overwrote `data/Fribourg_10pct/run_config.xml` (a file written by MATSim at the start of a run) and the previous content could not be restored; the file is only a copy of the config of the last run and nothing reads it.

### 21.1 Euler scripts (`scripts/euler/`, nothing submitted, the cluster was not contacted)
- `env.sh`: the only place with run settings, sourced by `common.sh` and so by every job (S0a, S0b, S1 smoke): `CPUS=12`, `THREADS=12` (global.numberOfThreads, replanning), `QSIM_THREADS=12`, `JAVA_XMX=12g`, `RANDOM_SEED=518745` (seed of the baseline config), `FLOW_CAP_FACTOR=0.1`, `STORAGE_CAP_FACTOR=0.1778279410038923` (= 0.1^0.75), `LAST_ITERATION_S0=60`, `S1_SMOKE_LAST_ITERATION=3`, Java module `stack/2024-06 openjdk/25`, Java 25 or later checked at start. Local Java here is OpenJDK 27.0.1.1+4-22; the code targets 25.
- **Assumed, to be filled in by the user** (all overridable by environment variable, marked at the top of `env.sh`): `EULER_ACCOUNT` empty (no `--account` passed), `TIME_LIMIT=06:00:00` (old S0: about 62 s per iteration on 12 cores, 60 iterations about 1 h), `MEM_PER_CPU=2000M` (24 GB in total), the module names (not verified, `module avail openjdk`), `RUN_ROOT=$SCRATCH/abmt` with `data/`, `dist/` and `r/<run>/` below it (short paths).
- `common.sh run_variant`: per-run directory `$RUN_ROOT/r/<variant>_<last iteration>it_<MMDD-HHMM>/` (naming in `env.sh`) with `jar/`, `config/` (symlinks to the data, copies of the config, `migrated/`, `drt_s1_inputs/`), `output/`, `meta/` (jar SHA256, config SHA256, inputs SHA256, `git describe`, hash of `git status`, command line); `meta/` is copied into `output/meta`.
- `s0a.sbatch`, `s0b.sbatch`, `s1_smoke.sbatch`, `submit.sh <s0a|s0b|s1_smoke> [--dry-run]`, `build_dist.sh` (local build into `dist/`).
- `compare_runs.py` (test `test_compare_runs.py`): shares by main mode from `output_trips.csv.gz` against the old S0 reference (car 43.8, car passenger 11.9, PT 8.8, walk 17.8, bike 2.0), aggregate distances, deviation per mode in percentage points, criterion `--threshold 3`. **If neither variant meets it nothing is calibrated before the user is told.**
- `check_s1_smoke.py` (test `test_check_s1_smoke.py`): see 21.5.

### 21.2 Stops accepted
94 stops, 13 destination stops, 4 stops that need marking, accepted by the user. The 5 clusters of non-home destinations that could not be served are now listed in `drt_stops/summary.txt` (the generator records them; the stops are byte-identical to the accepted ones, only the summary changed): town (2567915, 1191651) 15 locations / 67 visits; town (2568012, 1194155) 5 / 53; town (2570342, 1194391) 4 / 16; corridor (2568320, 1200246) 5 / 14 (the faster-road repair is for town only); town (2569505, 1193068) 4 / 5. Reason in town: no eligible link up to 50 km/h within reach.

### 21.3 Step 6, PtPredictor with drt legs (done)
`SwissDrtPtPredictor` (bound in `DrtPtModeChoiceModule`, registered after `SwissModeChoiceModule`) extends `PtPredictor`, delegates when the trip has no drt leg, else returns `DrtPtVariables`. A drt leg counts as a vehicular stage (transfers), its wait always counts (also as first stage), expected waiting = (1-r) W multiplier, in-vehicle = (1-r) T + r T_reject with T_reject = rejectionTimeFactor x unshared + rejectionFixedSeconds, `drtConstant` per drt leg, fare as for the replaced bus pair (`DrtLegs` stores the stops) plus the surcharge. Tests: `TestSwissDrtPtPredictor` (13), `TestSwissPtDetailedUtilityEstimatorDrt` (4), `TestDrtPtModeChoiceModule` (1).

### 21.4 Step 5, teleport on rejection (done)
- `RejectionFallbackPassengerEngine` decorates the default DVRP passenger engine (installed by `DrtPtQSimModule` as an overriding QSim module, rebinding the modal `PassengerEngine`; the default engine stays under its own key as delegate). No access to the package-private DVRP tracker is needed: the decorator is the modal event handler, so the default engine never sees the rejection and never aborts the agent. In the first time step after the event the leg becomes a teleported leg of mode `drt_rejected` (route time = factor x unshared ride time + fixed seconds, attribute `drtpt.rejected`), through a `DefaultTeleportationEngine`; the routing mode stays `pt`.
- Counts: `DrtRejectionStats` by origin group x coarse period x distance class, written per iteration to `drt_rejections.csv` (rows plus an `all` row); `drt_utilisation.csv` has a new column `stuck_agents`.
- Tests (`TestDrtPtRejection`, toy scenario, 1 vehicle, maxWait 70 s): 6 requests, 1 scheduled, 5 rejected, zero stuck, 5 `drt_rejected` arrivals, travel time as specified, file counts equal the events. Control: without the fallback every rejected agent is stuck (5 of 5), so the zero-stuck assertion is not empty. DRT requires maxWaitTime of at least the stop duration (60 s), so the toy needs 70 s, not 5 s.
- The toy test helper was moved to `ToyDrtPtScenario`; `TestDrtPtMobsim` uses it.

### 21.5 Step 3c, start-up reroute (done) and 3d, S1 smoke job (scripted)
- `DrtPtStartupReroute` (a `PersonPrepareForSimAlgorithm`, runs once before the first mobsim, parallel over persons): a trip is rerouted if one of its legs has a transit route whose line or route is not in the mobsim schedule (this covers the removed 533 and 540 and anything else stale; chained routes are checked too). The rerouting uses the routing module of `pt` (routing copy, prior pseudo-schedule, leg rewrite), keeps vehicle, activities and all other trips. Result in the log and in `drt_startup_reroute.csv` (plans checked, trips rerouted, with drt leg, without). The population file is not edited.
- Static count in the population file (no simulation): **61 PT legs** on the removed lines, 37 on 92-533-j26-1 and 24 on 96-239-j26-1, so at most 61 trips. How many are rerouted and how many contain a drt leg is only known after the Euler smoke run (`drt_startup_reroute.csv`). Toy test (`TestDrtPtStartupReroute`): 6 agents, 4 with a stale route: 4 rerouted, all 4 with a drt leg, no plan references a missing route afterwards; plus a unit test that a route in the schedule is not touched.
- `s1_smoke.sbatch`: `fribourg_config_s1.xml`, iterations 0 to 3, events and plans written at the last iteration, same env as S0. The pseudo-schedule is fixed because the feedback loop (step 7) does not exist yet: the estimator receives no observations, every rebuild gives the prior. A rebuild still runs at every iteration start (about 7 s).
- `check_s1_smoke.py <run dir>`: checks DRT rides > 0, zero stuck agents (utilisation column and `stuckAndAbort` events), rejection count in the file equal to the events, no `TransitDriverStarts` on `drtsyn_` routes, every trip with a drt leg has routing mode `pt` on all legs, start-up reroute happened; prints utilisation and waits per iteration. Exit code 1 if a check fails.

### 21.6 Still open
Step 7 (feedback loop feeding `PooledDrtEstimator` from events), step 8 (S1 run), the S0a/S0b runs on Euler and their comparison.

### 21.7 Local test runs on a 0.1 % sample (2026-12-04, requested by the user; not results)
- Sample: `data/Fribourg_10pct/test_0p1pct/population_0p1pct.xml.gz`, a random 1 % of the 10 % file (seed 1) plus all 51 persons on lines 533/540 (711 persons); `eqasim.sampleSize` 0.001, flow 0.001, storage 0.005623. The sample is biased toward DRT users, so DRT numbers are not representative. Outputs: `s0_0p1pct_2it`, `s1_0p1pct_2it` (2 iterations each, same overrides).
- **Bug found**: `RunSimulation` configures QSim components a second time for the SBB transit engine, which replaced the configurator's call that activates the DVRP components: drt legs were teleported (and `DrtVehicleDistanceStats` threw a NullPointerException on the `drt` teleportation arrival). Fixed in the runner for runs with the `drtPt` module.
- **Bug found**: header of `drt_utilisation.csv` lacked `stuck_agents`. Fixed. `build_dist.sh` copied the stale `switzerland-2.0.0.jar` instead of the fresh `switzerland.jar`. Fixed.
- Transit drivers (ids `pt_...`) are reported as stuck at the end of the 30 h day (3,819 of 3,838 events) and are no longer counted by the handler and `check_s1_smoke.py`.
- Result S1: start-up reroute 60 trips, 59 with a drt leg; 68 DRT rides in 2 iterations; 25 of 58 and 19 of 54 requests rejected; every rejection teleported (counts equal the events); no synthetic line in the mobsim; all drt trips keep routing mode `pt`. Mean wait 3695 s and 2146 s (3 vehicles for a DRT-heavy sample, not representative).
- **Stuck persons are a baseline phenomenon**: S0 on the same sample has 19 (iteration 0) and 20 (iteration 1) stuck persons, S1 has 18 and 19, nearly the same persons, almost all waiting for PT at the end of the day. So `check_s1_smoke.py` check "zero stuck persons" is too strict: it should compare with an S0 count (open). One person (6842419) is stuck only in S1 (a drt leg, then waiting for PT).

## 22. Sixth round (2026-12-07): seed replications, cohort check, stuck persons

### 22.1 Seed override and replication jobs (prepared, not submitted)
- `env.sh`: `SEED` from the shell, default 518745 (the seed of the first runs); `RANDOM_SEED="$SEED"`, checked to be an integer. It is the only setting that may differ between runs of a variant. `submit.sh` passes it to the job (`--export ...,SEED=`), so the job sources the same value.
- The seed is in the run name: `<variant>_<last iteration>it_seed<seed>` (job `abmt-<run name>`, run dir `r/<run name>_<MMDD-HHMM>`, locally `results/<run name>/output`), and on its own line `seed=<n>` in `meta/run.txt`. The first runs keep their names `s0a_60it`, `s0b_60it`, `s1_60it` (all seed 518745).
- Replication seeds, fixed: **2nd seed 271828, 3rd seed 314159** (`REPLICATION_SEEDS` in `env.sh`). `scripts/euler/submit_seed.sh <seed> [--dry-run]` submits S0a and S1 with that seed; everything else is `env.sh` as for the first runs (module `stack/2024-06 openjdk/25`, 12 CPUs / threads / qsim threads, `-Xmx12g`, flow 0.1, storage 0.1778, 60 iterations, `fribourg_config_s0a.xml` / `fribourg_config_s1.xml`, so the same drtPt parameters).
- **2026-12-10:** extended to ten seeds per variant: 518745, 271828, 314159, 141421, 161803, 173205, 223606, 264575, 577215, 662607. The 18 new jobs (S0a and S1, jar `afca4b1`) were submitted on 2026-12-10, job ids 24344024 to 24344137.
- Jar: `dist/` at `eebdd16`. The first S1 ran with `266a4c9`; between the two only `RoutingModeAnalysisModule` (the binding `DrtPtModule` already had in S1) and a test were added, and the mobsim settings that `common.sh` now passes are already in `fribourg_config_s1.xml`. The replications therefore simulate the same model as the first runs.
- Checked locally with a fake `$SCRATCH` (dry runs of both seeds; the S1 job script with stub `java`: run name, `meta/run.txt` and `--config:global.randomSeed 271828` correct). Nothing was submitted.

### 22.2 Cohort check of the first seed (`scripts/euler/cohort_check.py`, S0a vs S1, seed 518745)
**Updated 2026-12-10 to the S1 re-run with the routing fix (section 23), `results/s1_60it_seed518745`.**
PT trips of S0a matched by trip_id (184,314 of 184,324 matched); DRT area as in the notebook (start or end within 500 m of a DRT stop). What they are in S1:

| cohort | trips | left PT | left [%] | -> car | -> car pass. | -> walk | -> bike | PT with drt leg | PT, no drt | of which lines or stops changed |
|---|---|---|---|---|---|---|---|---|---|---|
| (a) area, used 533/540 | 54 | 18 | 33.3 | 8 | 7 | 2 | 1 | 35 | 1 | 1 |
| (b) area, no 533/540 | 304 | 49 | 16.1 | 12 | 34 | 3 | 0 | 69 | 186 | 2 (1.1 %) |
| (a') outside area, used 533/540 | 2 | 0 | 0 | 0 | 0 | 0 | 0 | 2 | 0 | 0 |
| (c) rest of canton | 14,281 | 261 | 1.8 | 53 | 132 | 76 | 0 | 3 | 14,017 | 24 (0.2 %) |

- DRT area, gross: PT 358 -> 309 (matched trips), 67 leavers, 18 joiners (13 from car passenger, 4 car, 1 walk; 12 of them with a drt leg). At the rest-of-canton rates (leave 1.83 %, join 0.17 %) one would expect about 7 leavers and 9 joiners.
- **The unexplained leavers are not background switching.** Cohort (b) leaves PT at 16.1 % against 1.8 % in the rest (about 6 of the 49 would be background), and 69 of its 304 trips (23 %) now contain a drt leg, so the DRT reaches far beyond the former 533/540 riders. The trips of (b) that stay PT without DRT keep their lines and stops (1.1 % changed, 0.2 % in the rest): the effect is a switch of the whole trip, not altered PT routes of the remaining PT trips.
- Who leaves in (b) (line and stop breakdown of the superseded first S1 run, not recomputed): bus riders of lines 544 (29 of 52), 558, A00, 557, 234; 18 of 52 started or ended at a stop that 533/540 also served; they go mostly to car passenger (34) and car (14). The routing bug of section 23 is not the explanation: with it fixed, (b) loses 49 instead of 52 trips. Hypothesis, not tested: with the DRT in the routing copy, the router now returns PT routes with a DRT leg for these relations (cheaper in the router's generalised cost), which the mode choice values lower than the old bus route (expected wait W, up to 900 s in the corridor, and the rejection penalty), so PT loses to car passenger. Checking it needs the PT alternative of the leavers in S1 (the selected plans only hold the chosen mode).

### 22.3 Stuck persons (final iteration, `stuckAndAbort`, transit drivers excluded)
S0a 377, S1 378, none on a drt or drt_rejected leg in either (the same check as `check_s1_smoke.py`). The stuck persons are a baseline phenomenon (21.7), not a DRT effect.

### 22.4 Seed spread (`scripts/euler/seed_spread.py`)
Pairs S0a and S1 by the seed in `meta/run.txt` and prints, per seed and as mean / sd / min / max: area PT trips and their change (trips, pp), area mode shares of both runs, and the S1 DRT KPIs (requests, rejection rate, mean and p75 wait). First seed (re-run of section 23): area PT 359 -> 309 (-50 trips, -0.90 pp); DRT 122 requests, 12.3 % rejected, mean wait 6.0 min. Tested on synthetic two-seed runs (`test_seed_spread.py`).

**Ten seeds (2026-12-10).** All 18 replication jobs ended with exit 0; the downloaded files match Euler's in size (no checksums compared, and the health checks of the notebook were not run on the new runs). `results/seed_spread_10seeds.csv`:

| DRT area, 10 seeds | mean | sd | min | max |
|---|---|---|---|---|
| PT trips S0a | 357.3 | 4.2 | 348 | 363 |
| PT trips S1 | 308.0 | 3.3 | 303 | 313 |
| PT change [trips] | -49.3 | 5.3 | -57 | -37 |
| PT change [pp] | -0.89 | 0.10 | -1.03 | -0.66 |
| PT share S0a / S1 [%] | 6.44 / 5.55 | 0.08 / 0.06 | | |
| DRT requests per day | 118.5 | 3.3 | 114 | 124 |
| DRT rides per day | 103.8 | 3.5 | 99 | 110 |
| DRT rejection rate [%] | 12.4 | 2.0 | 9.3 | 16.0 |
| DRT mean wait [min] | 6.1 | 0.4 | 5.4 | 6.6 |

The PT loss in the DRT area (about 14 % of the S0a area PT trips) is not seed noise. Its cause is still not explained, and the seeds say nothing about sensitivity to the fleet size, the mode parameters or the 10 % sample. The DRT KPIs here are those of the final iteration.

## 23. Free-flow routing bug and S1 re-run (2026-12-10)

- **Bug:** `FreeFlowTimes` built `FreespeedTravelTimeAndDisutility(0.0, 0.0, 0.0)`, so every link cost 0 and the path between two stops was arbitrary. It inflated the expected DRT ride time T (half of all stop pairs more than twice too long at iteration 0, up to 450 min), the DRT leg distance and the free-flow denominator of the ride ratio. S0, S0a and S0b do not use this code.
- **Fix:** `06f28e5` (cost = free-flow time), test `TestFreeFlowTimes`.
- **Re-run:** `s1_60it_seed518745` (job 24335921, jar `afca4b1`, 60 iterations, health checks passed). The first S1 (`results/s1_60it`) is superseded.

| seed 518745 | first S1 (bug) | re-run |
|---|---|---|
| DRT requests / rides per day (last 10 it.) | 112 / 95 | 122.5 / 108 |
| DRT rejection rate [%] (last 10 it.) | 15.4 | 11.7 |
| DRT mean wait [min] (last 10 it.) | 6.0 | 5.8 |
| DRT vehicle-km per day (last 10 it.) | 471 | 535 |
| longest stop-pair T, final iteration [min] | 458 | 43 |
| PT share, whole run [%] (S0a 7.94) | 7.91 | 7.93 |
| PT change in the DRT area beyond the canton [pp] | -0.97 | -0.91 |

The bug lowered DRT demand somewhat, but it does not explain the PT loss in the DRT area. This comparison is of one seed; the ten-seed result is in 22.4.

## 24. Scenario `s1town`: DRT replaces only line 533 (2026-12-10, branch `drt-town-only`, submitted, no results yet)

- **Scope:** line 533 is the only line that runs entirely inside Avenches; it is replaced by DRT. Line 540 stays a bus on its whole route, including its stops in Avenches. No corridor zone (`drtPt.corridorCentres` empty).
- **Inputs** (new, gitignored): `data/Fribourg_10pct/drt_s1town_inputs/`, `fribourg_config_s1town.xml` (a copy of the S1 config with these paths, empty `corridorCentres` and `periodBoundaries` 34200,47820,60360). No Java change: `PrepareDrtPtScenario` and `GenerateDrtStops` with `--lines 533`, other options as for S1 (regenerating the S1 inputs this way gave identical files).
- **Differences to S1:** 65 stops (all town; S1: 94), 3,956 synthetic lines (8,454), service 06:17 to 20:29 as line 533 (06:00 to 20:54). Fleet unchanged: 3 vehicles of 8 seats, depot at Avenches gare.
- **Euler:** variants `s1town_smoke`, `s1town`. Compare with the S0a run of the same seed. `seed_spread.py` takes the DRT area from the S1 stops, so S1 and `s1town` are measured over the same area.
- **Chained submission:** `scripts/euler/submit_chain.sh s1|s1town` submits the smoke run and the full run with `--dependency=afterok`. The full job first runs `check_s1_smoke.py` on the smoke run (`meta/smoke_check.txt`) and does not simulate if a check fails.
- **Submitted 2026-12-10 23:30:** smoke job 24389669 (`r/s1town_smoke_3it_seed518745_1210-2330`), full job 24389671 (`r/s1town_60it_seed518745_1210-2330`), jar `afca4b1`. Uploaded inputs match the local files by sha256.

### Where to pick up
1. Mails to the ETH address report the end of each job. A cancelled full job (smoke job failed) shows as `CANCELLED` in `sacct`.
2. With the VPN on: `ssh euler 'sacct -j 24389669,24389671 -X -o JobID,JobName%40,State,ExitCode,Elapsed'`.
3. If both are `COMPLETED`: download `output/`, `meta/` and `run.log` of the full run to `results/s1town_60it_seed518745/` (before the scratch purge, about two weeks).
4. Compare with S0a of seed 518745: `scripts/euler/seed_spread.py --s0a results/s0a_60it --s1 results/s1town_60it_seed518745`; the same with `results/s1_60it_seed518745` gives the S1 figures.
5. `results/` and `data/` are gitignored: a second computer gets neither the scenario nor earlier runs from git.
