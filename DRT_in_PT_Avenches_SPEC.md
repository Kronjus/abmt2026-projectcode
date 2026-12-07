# DRT as part of PT: Avenches lines 533 and 540 (implementation spec)

Audience: Claude Code, working inside the `abmt2026-projectcode` repo (eqasim-java on MATSim, Fribourg 10% scenario, runs on the ETH Euler cluster). Project convention: use `ch_cmdp` where the project says to (instead of `ch`).

This file is a spec, not finished code. Class and method names marked **VERIFY** come from memory of eqasim 1.5.0 / MATSim 15.0 and must be checked against the versions actually in the repo before you rely on them. Do the discovery tasks in section 3 first.

## 1. Goal and decisions

- Replace bus lines **533 (Aventibus, Avenches - Oleyres)** and **540 (Avenches - Villars-le-Grand - Cudrefin)** with on-demand DRT, **integrated into public transport**.
- Kept as they are: 535, 538 (CarPostal), 544, 556, N14 (TPF), and all rail. Avenches gare is the main rail transfer point.
- One shared DRT fleet serves both areas: the **town zone** (former 533 plus the Avenches stops of 540) and the **corridor** (Villars-le-Grand, Chabrey, Champmartin, Cudrefin).
- For the agent, DRT is just a PT line. DRT is not a separate mode in mode choice. There is one `pt` trip; some of its legs are executed as real DRT.
- Base case first: the unmodified Fribourg scenario (60 iterations) is the baseline S0. Nothing below changes S0.

### Decisions already taken by the user (do not re-ask)

| Topic | Decision |
| --- | --- |
| D1 Fleet | **3 vehicles** to start. **No sweeps yet**: get one working run first. The **10% synthetic population stays as it is** (course requirement). |
| D3 Rejections | **Teleport the rejected leg at a penalty and count rejections** (section 4.4). Rejection is also modelled as a probability in the utility (4.3). |
| D4 Train connections | **Padding** of expected ride time for legs ending at Avenches gare (4.1). |
| D6 Scope | **S1 only.** S2 (DRT as its own eqasim mode, Corsica approach) is out of scope. |
| D11 Estimation | W and r are estimated by origin group x 4 coarse periods (not 30-minute bins) from the raw observations of the last `poolIterations` = 10 iterations (quantile and rejection rate from the pooled sample). Pair level only with at least `minObs` pooled observations. T = pair free-flow time times the observed ratio pooled by group and period. **No second smoothing**; log nObs per level and the change of W and r per iteration, and report oscillation (section 4.1). Replaces `binMinutes`, `lambdaMin` and the distance classes of r. |
| D12 Destinations | Non-home activity clusters with at least 3 locations or 20 visits get a stop (ranked by visits, 50 km/h repair rule with `needs_marking`, cap 100 stops). Fribourg: 94 stops, town homes 97.2% covered. Section 4.0. |
| D10 Stops | The DRT stops are **generated like the Uvrier pilot** (about 150 m apart on slow roads, every resident within `coverageRadius`, anchors at the former bus stops and schools), not just the former 533/540 bus stops. Part of step 1, see section 4.0. |
| D8 Fare | A rewritten DRT leg is priced like the bus stop pair it replaces, as part of the whole journey, with the same subscriptions. `drtFareSurcharge` (default 0). Replaces the earlier "no fare change", which made DRT-only trips free (section 4.3). |
| D9 Baseline | S1 is compared **only with an S0 re-run on the current code** (the old S0 came from an older build). Same capacity factors in S0 and S1. Mode parameters are those of the build that produced S0, not recalibrated (NOTES_discovery.md, sections 16 and 17). |

Interpretation note for the report: 3 vehicles serving a 10% population is equivalent to about 30 vehicles at full scale for the same demand per vehicle. Waiting times, rejection rates and occupancy will therefore look better than a real small fleet would deliver. State this limitation explicitly when presenting S1 results, and treat service quality as an upper bound.

Line data (2024 network sheets, Canton of Vaud) must be checked against the GTFS year the scenario uses. Verify that lines 533 and 540 exist in the scenario schedule under those numbers.

## 2. Core concept

Routing and execution see different things:

| Stage | What it sees |
| --- | --- |
| RAPTOR routing | Real schedule (without 533/540) plus **synthetic DRT lines** built from last iteration's DRT performance |
| Leg rewrite | Every leg on a synthetic route is converted to a real `drt` leg (with a `DrtRoute`) |
| Mobsim (QSim) | Real schedule only, plus the real DRT fleet. It never sees a synthetic line |

Loop, once per iteration k:

1. `PseudoScheduleBuilder` turns iteration k-1's observed DRT waits, ride times and rejections into synthetic transit lines and a rejection-rate table.
2. RAPTOR data is rebuilt from `base schedule + synthetic lines` at iteration start.
3. During replanning, the PT routing module rewrites synthetic legs to `drt` legs, and mode choice evaluates the PT alternative including the expected rejection cost.
4. The mobsim runs the plans. The DRT dispatcher serves the `drt` legs; rejected requests are teleported at a penalty.
5. After the mobsim, DRT performance is collected and fed to step 1.

Why synthetic lines work: for a stop pair with expected wait W, give it departures every h = 2W minutes. RAPTOR's implicit average wait is then h/2 = W. In-vehicle time on the synthetic line = expected ride time T.

### How the DRT dispatcher behaves (matters for what W and r mean)

This is MATSim's standard insertion heuristic:
- Each vehicle has an ordered list of committed stops. A new request tries every insertion position of pickup and dropoff into every vehicle's list.
- An insertion is feasible only if the new passenger is picked up within `maxWaitTime`, rides within `maxTravelTimeAlpha * directTime + maxTravelTimeBeta`, and no already-committed passenger violates their own limits.
- The cheapest feasible insertion wins (added drive time). If none exists, the request is **rejected**.
- Decisions are immediate, and existing stop order is not re-optimised afterwards.
- So a request whose pickup lies on a vehicle's current route is typically inserted into that vehicle. A request with no nearby vehicle waits longer or is rejected.

Consequences:
- Wait time is a skewed distribution, not one number. A mean W underestimates it.
- Rejection depends on fleet state at the moment of the request (load, vehicle positions, slack of committed passengers). Agents choose at routing time without knowing that state, so the right quantity for the choice is the **expected** rejection rate per (origin group, time bin, distance class), not a per-request state. See 4.1 and 4.3.

## 3. Discovery tasks (do these before writing code)

Inspect the repo and the eqasim/MATSim jars on the classpath, and write the findings into a `NOTES_discovery.md`:

1. Versions: eqasim-java and MATSim versions in `pom.xml`. (eqasim 1.5.0 / MATSim 15.0 expected.)
2. DRT in eqasim: read `org.eqasim.core.simulation.modes.drt` (`AdaptConfigForDrt`, `CreateDrtVehicles`, the DRT utility estimator, the analysis module producing `eqasim_drt_passenger_rides.csv`) and the Corsica DRT example. Reuse its config and module setup. Do **not** let it register `drt` as a mode-choice alternative.
3. The PT utility path in eqasim: find `PtUtilityEstimator`, `PtPredictor`, `PtVariables` (**VERIFY** names). Note exactly how `PtPredictor` classifies legs by mode (walk, transit_walk, pt, and so on) and how it computes waiting, in-vehicle time, access/egress, transfers.
4. How eqasim routes a `pt` alternative: which `RoutingModule` is bound for `pt` (SwissRailRaptor), and how eqasim caches or uses the resulting `TripRouter` per thread.
5. How SwissRailRaptor builds its data (`SwissRailRaptorData`, its provider, `RaptorStaticConfig`) and where it is bound. Decide how to override the provider so the data can be rebuilt each iteration (typically `controller.addOverridingModule` with a `Provider` that reads a holder).
6. Main-mode identification: how eqasim decides a trip's main mode (`MainModeIdentifier`), and how `routingMode` attributes are set on legs. A trip containing only `drt` legs must still count as `pt` (see risk R4).
7. Scoring: whether the scoring config needs `modeParams` for `drt` and for the rejection fallback mode `drt_rejected` (MATSim throws if a leg mode has no scoring parameters).
8. DVRP/DRT network handling: `DvrpConfigGroup.networkModes`, link `allowedModes`, `qsim` settings. Copy what the Corsica example does.
9. Whether lines 533 and 540 exist as `TransitLine`s with those ids in the scenario schedule; list their routes, stop facilities, departures, and service hours.
10. **Rejection hook**: find where MATSim handles a rejected DRT request (**VERIFY**: the rejection is emitted as `PassengerRequestRejectedEvent` by the unplanned-request inserter, and `PassengerEngine` reacts by setting the passenger to abort, which causes stuck-and-abort). Determine the cleanest way to intercept it so that the agent is teleported to the destination instead (section 4.4): a replacement or decorator of the passenger engine's rejection handling in a QSim module, or switching the agent's current leg to a teleported leg. Write down which approach works in this version and what it needs. If no clean hook exists, report this to the user before improvising (fallback in 4.4).

## 4. Components

Suggested package: `org.eqasim.<project>.drtpt` (match the repo's existing package naming). Suggested classes below; adapt names to what you find.

### 4.0 DRT stops (step 1, generated like the Uvrier SmartShuttle pilot)

Uvrier had 17 virtual stops about 150 m apart, mostly on roads limited to 30 km/h, spread so that every resident has a stop near their home, with strategic anchors (the rail station, the school, the shopping centre), each marked only by a sign. `GenerateDrtStops` (`DrtStopGenerator`) does the same for Avenches, with every value in `DrtPtConfigGroup`:
- **Anchors**: the former stops of lines 533 and 540, merged by name (43 facilities into 22 anchors), and school sites (clusters of education facilities within 150 m, only sites with at least `educationMinFacilities` = 2 facilities count as key destinations). A shopping centre cannot be identified: the scenario has no shop names or sizes. An anchor moves to the nearest free car link of the depot's component within `anchorSnapDistance`.
- **Infill**: stops about `stopSpacing` (150 m) apart on car links with freespeed up to `maxStopSpeedKmh` (30), only within the town radius or a village core, only on links near homes, never closer than `minInfillDistance` (75 m) to another stop (farthest-point rule), then a greedy set cover so that every home has a stop within `coverageRadius` where an eligible link exists.
- **Destination anchors (decided)**: non-home activity locations (education, shop, leisure, work, other; the locations that the 10% sample visits in its plans, with their number of visits) that no stop reaches are grouped within `clusterRadius` (300 m). A cluster gets a stop if it has at least `destinationMinLocations` (3) locations or at least `destinationMinVisits` (20) visits; clusters are served in the order of their visits, on the eligible link that reaches the most visits and at least one location of the cluster. A cluster in town that only roads up to `repairMaxSpeedKmh` (50) reach may use the repair rule, with `needs_marking = true`. Visits are plan activities of the sample (one visit is about ten real activities). The total stays within `maxStops`; if more would be needed the run stops and reports. Fribourg: 433 destination locations, 13 destination stops (12 town, 1 corridor), 3 of them marked; 5 clusters could not be served (no eligible link within reach).
- **Rules**: at most one stop per link; every stop on a link of the strongly connected component of the depot; no stops on fast roads between villages.
- **Coverage** is measured against the home facilities of the 10% sample (beeline and an estimated walking distance), and the run fails if fewer than `minTownCoverage` (90%) of the town homes are covered. The run stops and reports if there would be more than `maxStops` (100) stops.
- **Outputs** (new files, S0 inputs untouched): `drt_stop_facilities.xml.gz`, `drt_stops.csv`, `stop_groups.csv`, `former_to_stop.csv`, `drt_stops.gpkg` (layers stops, eligible_links, homes, homes_uncovered, former_stops, EPSG:2056) and `summary.txt`.
- **SwissRailRaptor access/egress**: `transitRouter.searchRadius` is 400 m (extended by `extensionRadius` 400 m if nothing is found) and `maxBeelineWalkConnectionDistance` is 300 m, walk speed 1.3 m/s with beeline factor 1.3. With stops about 150 m apart an agent finds about ten DRT stops within the search radius, so the radius is sufficient and needs no change. A 150 m beeline distance is about 195 m of walking, about 2.5 minutes.

### 4.1 PseudoScheduleBuilder (the research core)

Runs after the mobsim of iteration k-1 (an `IterationEndsListener`) and produces the model for iteration k.

**Input events**: use MATSim's DRT/DVRP passenger events (**VERIFY**: `DrtRequestSubmittedEvent`, `PassengerRequestScheduledEvent`, `PassengerRequestRejectedEvent`, `PassengerPickedUpEvent`, `PassengerDroppedOffEvent`). `DrtEventSequenceCollector` in the DRT analysis code already groups them per request; reuse it if present.

Per request (served or rejected), in `PooledDrtEstimator.Observation`:
- wait = pickedUp.time - submitted.time (a rejected request counts as `maxWaitTime` when `rejectedAsMaxWait = true`, default)
- ride = droppedOff.time - pickedUp.time, and the free-flow car time of the same stop pair
- stop pair (i, j) from the request's from/to link, mapped to the DRT stops (one stop per link, so the link-to-stop map is unambiguous)
- origin group (town or corridor, by location of the origin stop) and **coarse period** = the period of the submission time. There are 4 periods whose boundaries (`drtPt.periodBoundaries`) are derived from the service of the removed lines: quartiles of their departures, so each period has the same scheduled supply (Fribourg: 06:00 to 09:30, 09:30 to 13:30, 13:30 to 17:30, 17:30 to 20:54). No 30-minute bins.

**Pooling, no smoothing (decided)**: the raw observations of the last `poolIterations` (default 10) iterations are pooled, then the wait quantile (`waitQuantile`, default 0.75, or the mean with `waitStatistic = mean`) and the rejection rate are computed from the pooled sample. There is **no second smoothing** on top of the pooled estimates. Reason: the wait distribution is skewed, agents should not be told the mean when the realised wait is often far above it, and at 10% each iteration has too few observations to estimate anything.

**Estimates**, by origin group x coarse period, and the first level that has at least `minObs` (default 3) pooled observations:
1. same pair and period, **only when its pooled number of observations is at least `minObs`**
2. same origin group and period
3. same origin group, all periods
4. all observations
5. prior (iteration 0, or when nothing else exists): W = `priorWaitMinutes` (default 5), r = 0, ride ratio = `detourFactor` (default 1.3)

- **W** = pooled quantile of the waits at the level used. **r** = rejected requests over all requests of the pooled sample at the level used (same levels; the distance class of the earlier draft is dropped).
- **T** = free-flow car time of the pair times the observed ratio ride / free-flow, pooled by origin group and period (levels 2 to 4, prior `detourFactor`). A pair therefore always gets its own length, with a ratio estimated from many pairs.
- **Diagnostics per iteration** (`drt_pseudo_convergence.csv`, `drt_pseudo_cells_iter<k>.csv`): the number of (pair, group, period) queries answered at each level for W and for r, the pooled requests and iterations, the mean absolute change of W (seconds) and of r between iterations over the (group, period) cells, and the number of cells whose W oscillates (the last four changes alternate in sign and each exceeds 5% of W). If W oscillates this is reported, not smoothed away.
- Diagnostics for analysis only, not an input to the model: at every request submission log the fleet state (number of passengers on board and assigned for the best candidate vehicle, time to pickup of the nearest vehicle) to `drt_request_state_iter<k>.csv`.
- Utilisation per iteration (`drt_utilisation.csv`, `DrtUtilisationHandler`): requests per day, rejected, rides, vehicle utilisation (time with a passenger on board over service time), mean occupancy while occupied, and the idle share (service time without an assigned, unfinished passenger).

**Stop groups** (file `stop_groups.csv`: `stopFacilityId,group` with `town` or `corridor`, written by the stop generator, covering every DRT stop exactly once). The group is assigned by **location**, not by name: the nearest town or village centre whose radius contains the stop (`drtPt.townCentres`, `drtPt.corridorCentres`, `townRadius`, `villageCoreRadius`). Town: Avenches (radius 2,500 m around the station) and Oleyres. Corridor: the cores (450 m) of Villars-le-Grand, Chabrey, Champmartin, Cudrefin. Wait and rejection statistics are kept per origin group, because a vehicle out in the corridor makes town waits longer.

**Why pooling (measured, see NOTES_discovery.md section 18)**: in the old S0 only 61 sample legs per day used lines 533 and 540 (38 and 23). Per day that is about 0.0003 observations per (pair, 30-minute bin) and about 2 per (all pairs, bin). With the 10-iteration pool and 4 periods an (origin group, period) cell gets about 100 to 300 observations, the pair level is rarely reached, and the levels 2 and 3 carry the estimates. The share of queries per level is logged every iteration, which shows whether this holds once the DRT demand is known.

**Synthetic lines**:
- One `TransitLine` and one `TransitRoute` per ordered stop pair (i, j) with straight-line distance above `minPairDistance` (default 300 m; shorter pairs are walkable).
- Route id prefix **`drtsyn_`** (this prefix identifies synthetic routes everywhere).
- Two stops: i at offset 0, j at offset T. Transport mode string for the route: `drtsyn` (**VERIFY** the SwissRailRaptor mode-mapping config: route mode to passenger mode).
- Departures for each bin b: every h_b = 2 * W_b minutes, inside the original service hours of lines 533 and 540 (take hours from the schedule per day type; the scenario is a typical weekday).
- Add dummy transit vehicles and vehicle types if SwissRailRaptor data creation requires them.
- **Padding (D4)**: for legs ending at Avenches gare, add `garePaddingMinutes` (default 5) to T, so arrival-to-train connections hold up (the Uvrier pilot padded promised times by 15 min for the same reason). Log missed connections at the gare in the analysis.
- **Stops (decided, replaces "only the former bus stops")**: the DRT stops are generated in step 1 like the Uvrier pilot (section 4.0) and read from `drtPt.stopFacilitiesPath`. The former bus stop facilities stay in the base schedule (their links stay valid), but they are not what the synthetic lines use: every former facility is mapped to the DRT stop that replaces it (`drtPt.formerToStopPath`, 43 facilities merged by name into 22 anchors).
- **Transfer relations**: the schedule relations removed in step 1 (`removed_transfer_times.csv`, 40 rows, they point at stops no remaining route serves and crash SwissRailRaptor) are re-added in the routing copy with both ends mapped through `former_to_stop.csv`. Add a relation only if both mapped stops are served by a synthetic line, and drop duplicates.
- **Fare zones**: DRT stop ids start with the UIC number of the anchor (or of the nearest anchor for infill stops), because `SwissPtRoutePredictor` and the zone registry look the fare zones up by the first token of the stop id. Do not rename the ids.
- **Size (measured)**: 94 stops give 8,742 ordered pairs, 8,454 above `minPairDistance` (300 m), so 8,454 synthetic lines and about 760,860 departures per day at the prior wait of 5 min (headway 10 min, service 06:00 to 20:54), against 173 lines and 9,555 departures in the base schedule (80 times as many). Measured on the prepared Fribourg schedule: the SwissRailRaptor data build takes 6.8 s with about 304 MB heap (with the whole scenario loaded), and a routing query about 1.5 ms against 0.3 ms for the base schedule. Both are acceptable per iteration (an iteration takes about 62 s). The earlier 80-stop set (before the destination anchors) gave 6,074 lines, 546,660 departures, 3.6 s and 0.9 ms. Still apply the cap `maxStops` and prune pairs with zero demand over several iterations if the departure count has to come down (keep a minimum set of pairs so demand can appear).
- Block two consecutive synthetic legs (A to B then B to C): the direct pair A to C always exists. Count them in a diagnostic and, if they occur, add a transfer penalty or reject them in the rewrite step.

**Outputs per iteration**: `drt_pseudo_schedule_iter<k>.csv` (pair, group, period, W, T, r, and the level used for each), `drt_pseudo_cells_iter<k>.csv` (the (origin group, period) cells with nObs and level), `drt_pseudo_convergence.csv` (one row per iteration), `drt_utilisation.csv`.

### 4.2 Routing

**Base schedule**: at scenario preparation, remove lines 533 and 540 (lines, routes, departures, and their transit vehicles) from the schedule that goes to the mobsim. Keep their stop facilities. Write the prepared scenario to new files; never overwrite the baseline S0 inputs.

**Routing copy**: `base schedule + synthetic lines`, used only to build `SwissRailRaptorData`.
- Rebuild the data at `IterationStartsEvent` (after the pseudo-schedule is updated), store it in a holder, and have the overriding `Provider` read the holder.
- Never modify the data during replanning (replanning is multithreaded).
- Never put synthetic lines into `scenario.getTransitSchedule()`.

**Leg rewrite**: wrap the routing module bound for `pt`. After delegating to SwissRailRaptor:
- For every `Leg` whose route is a `TransitPassengerRoute` with route id starting `drtsyn_`, replace it with a leg of mode `drt` carrying a `DrtRoute` between the boarding and alighting stop links.
- Fill the `DrtRoute` the way DRT's own routing does. **VERIFY**: prefer to reuse the DRT mode's route creator (`DrtRouteCreator`, injected for the `drt` mode) so unshared ride time, max travel time and max wait time are set consistently. Otherwise set `directRideTime`, `unsharedRideTime`, `maxWaitTime`, `maxTravelTime` and distance manually.
- Keep the surrounding walk legs and `pt interaction` activities unchanged.
- Keep the **routing mode `pt`** on all legs of the trip (`TripStructureUtils` routing-mode attribute), so later `ReRoute`/mode choice treat the trip as `pt`.
- Note on timing: the interaction activity before the DRT leg ends immediately in the mobsim. The agent requests DRT on arrival at the stop, so the mobsim measures the real wait. The expected W exists only in the routing estimate. This is intended.

DRT mobsim configuration (`multiModeDrt`, mode `drt`). Starting values; **no sweeps yet**, just fix sensible values and run:
- `operationalScheme = door2door` (requests only ever come from our rewritten legs between stop links; no separate stop-based or service-area setup needed)
- `stopDuration = 60`
- `maxWaitTime`: start at 900 s (15 min)
- `maxTravelTimeAlpha`: start at 1.5, `maxTravelTimeBeta`: start at 600 s (corridor rides are long; this controls pooling toward Cudrefin)
- `rejectRequestIfMaxWaitOrTravelTimeViolated = true` (rejections are explicit and counted; see 4.4)
- insertion search: `ExtensiveInsertionSearch` (the fleet is tiny)
- vehicle file: **3 vehicles**, capacity 8, `serviceBeginTime`/`serviceEndTime` from the removed lines' hours, depot link near Avenches gare
- scoring: `modeParams` entries for `drt` and `drt_rejected`

### 4.3 Utility and cost (eqasim)

- Mode choice keeps its existing modes. Only the `pt` alternative changes.
- Extend the PT predictor (**VERIFY** `PtPredictor`/`PtVariables`): add `drtInVehicleTime_min` and `drtWaitingTime_min`, computed from `drt` legs inside `pt` trips. Use the leg's expected T and the pseudo-schedule's W for the pair and bin (a lookup shared with the builder; no second source of truth).
- Extend the PT estimator: base case uses the **bus coefficients** for both new variables, so DRT counts like a bus. Parameters (all default to neutral): `drtConstant` (utility added per DRT leg, default 0) and `drtWaitMultiplier` (default 1.0).
- **Expected rejection cost (new)**: for every DRT leg, look up r for its (origin group, bin, distance class) in the rejection table. Replace the leg's expected time by the expected value over the two outcomes the mobsim will produce:

```
expectedTime = (1 - r) * (W + T) + r * T_reject
T_reject     = rejectionTeleportTime(leg)        # same formula as the mobsim fallback, section 4.4
```

  and feed that into the in-vehicle and waiting coefficients (time spent in the rejection fallback is charged at the in-vehicle coefficient, matching how the fallback leg is scored). Nobody is ruled out for good; a high r simply makes the DRT-containing PT alternative less attractive. The utility and the mobsim then agree on what a rejection costs.
- Transfers: a DRT leg counts as a normal PT boarding for transfer counts.
- **Cost (decided)**: a rewritten DRT leg is priced like the bus stop pair it replaces. In the cost model (`SwissPtRoutePredictor` builds the priced stages, `SwissPtCostModel` sums them) a `drt` leg inside a `pt` trip is a PT leg between its boarding and alighting stop, with the same fare logic, including subscriptions, and priced as part of the whole journey (DRT plus train is one ticket). The leg carries its stops as attributes (`drtpt.accessStopId`, `drtpt.egressStopId`, set by the leg rewrite, see `DrtLegs`), and the rewrite must give the `DrtRoute` the distance of the replaced PT leg so that distance-based fares agree. `drtFareSurcharge` (`DrtPtConfigGroup`, CHF per DRT leg, default 0) is charged on top, regardless of subscriptions and outside the maximum fare. Known limitation: the bus line's intermediate stops are not known for a DRT leg, so zones that were only visited in between are not counted. Test: a trip that used a bus on line 533 in S0 gets the same fare in S1 with a DRT leg between the same stops (`TestDrtLegPricing`).
- If DRT legs are classified incorrectly by the existing predictor (for example counted as car), fix this first. This is likely where the first test failures show up.

### 4.4 Mobsim edge cases

**Rejection handling (D3): teleport at a penalty and count.**
- When the dispatcher rejects a DRT request, the agent is not left stuck. Their current leg is executed as a teleported leg of mode `drt_rejected` from the origin stop to the destination stop, with
  `teleportTime = rejectionTimeFactor * unsharedRideTime + rejectionFixedSeconds`
  (placeholders: factor 2.0, fixed 600 s; both must be config parameters, because they define the cost of a rejection and enter the utility in 4.3). Document the chosen values.
- Each rejection is counted: write `drt_rejections_iter<k>.csv` with origin group, bin, distance class, requests, rejections, rate; plus a total per iteration. The count is a key output of S1.
- Assertion: after this change the number of stuck-and-abort agents caused by DRT must be zero. Fail the test run otherwise.
- Implementation: see discovery task 10. By default MATSim sets a rejected passenger to abort (stuck), which would drop the agent for the rest of the day and bias results. If no clean hook exists in this version, report back to the user. Fallback (ask first): set `rejectRequestIfMaxWaitOrTravelTimeViolated = false` so requests are accepted with long waits, and count stuck agents explicitly.
- Out of scope for now: within-day replanning of rejected agents, per-agent memory of rejections, and prebooking. Possible later extensions.

**Train connections at Avenches gare (D4)**: padding only (section 4.1). The dispatcher does not know a train is waiting. Measure missed connections; consider prebooking later.

**Scenario perimeter**: check that Avenches, Oleyres, Villars-le-Grand, Chabrey, Champmartin and Cudrefin are inside the Fribourg scenario and have population and activities. These places are in Vaud, at the edge of a Fribourg scenario. If Cudrefin is missing, the corridor will look empty for the wrong reason.

## 5. Scenarios and evaluation

| Scenario | PT supply in the Avenches area | DRT in routing |
| --- | --- | --- |
| S0 Baseline | 533 and 540 as scheduled | none |
| S1 DRT-in-PT | 533 and 540 removed, 3-vehicle DRT fleet | pseudo-schedule (this spec) |

Indicators, reported **separately for the town zone and the Cudrefin corridor**:
- Demand: PT and DRT trips in the area, mode shares, pure-DRT trips vs DRT legs inside PT chains.
- Service: wait and ride time (mean and 95th percentile), **rejection count and rate**, occupancy, pooling rate.
- Rail interface: transfers at Avenches gare, missed connections.
- Operations: DRT vehicle-km vs bus-km, empty km, fleet hours.
- Method: gap between the pseudo-schedule's predicted W, T and r and the observed values per iteration, and convergence of W and r.

Run S1 with the 60-iteration setup of S0 and the single parameter set above. **No sensitivity sweeps for now.** Keep every value that would be swept in the config (fleet size, capacity, alpha/beta, `maxWaitTime`, `poolIterations`, period boundaries, `waitQuantile`, `drtConstant`, `drtWaitMultiplier`, `garePaddingMinutes`, rejection penalty parameters), so sweeps are possible later without code changes.

## 6. Risks (watch for these)

- **R1** Pseudo-schedule oscillates or never settles: a longer pool (`poolIterations`), coarser periods, freeze W, T and r after N iterations.
- **R2** Too few DRT trips at 10% for stable estimates: fallback levels, the coarser rejection cells in 4.1, pooling by distance class.
- **R3** The MATSim version does not accept `drt` legs inside `pt` trips without intermodal config: register `drt` as an intermodal access/egress mode with zero search radius only to make the trip structure valid.
- **R4** Trips containing only `drt` legs get identified as mode `drt` (not `pt`) by the main-mode identifier, so mode choice or `ReRoute` mishandles them. Check `routingMode` attributes and eqasim's main-mode identification. Make a test for it.
- **R5** Scoring or analysis code throws on leg mode `drt` or `drt_rejected` (missing `modeParams`, unhandled mode in a predictor or analysis class).
- **R6** SwissRailRaptor data rebuild cost or thread-safety: rebuild only at iteration start, hand the new data over atomically.
- **R7** Avenches villages beyond the scenario perimeter (see 4.4).
- **R8** No clean hook to teleport on rejection (discovery task 10). Do not improvise silently; report to the user.
- **R9** Rejection rate and demand feed back into each other. If r oscillates, lengthen the pool before changing the model.

## 7. Implementation order and acceptance tests

Each step ends with a test that passes before the next step starts. Prefer a tiny scenario (a few agents, a handful of stops) over the full Fribourg run until step 7.

1. **Prepare scenario**: base schedule without 533/540, DRT config (3 vehicles), stops, stop groups. Test: the scenario loads; `TransitSchedule` has no routes of 533/540; stop facilities still exist. Stop generator tests (`TestDrtStopGenerator`): all anchors are included and all former 533/540 facilities are mapped to a stop; no two stops on one link and every stop link in the depot's strongly connected component (checked with MATSim's `NetworkCleaner`); nearest-neighbour spacing of the infill stops at least 75 m with a median between 75 m and 200 m; coverage figures are computed and written, and the town coverage must reach 90%; `stop_groups.csv` covers every stop exactly once; stop groups follow the location, not the name.
2. **Static pseudo-schedule** (fixed W and T from the prior, no feedback): builder produces the synthetic lines; routing copy builds. Test: RAPTOR finds a route between two former bus stops through a `drtsyn_` line; the base schedule contains no `drtsyn_` route.
3. **Leg rewrite**: Test (unit): a trip routed over a synthetic line comes back with a `drt` leg carrying a `DrtRoute`, routing mode `pt`, interaction activities intact. Also pure-DRT trips (stop to stop) keep routing mode `pt` (R4).
4. **One mobsim run**: a handful of agents with such plans. Test: events show DRT request, pickup, dropoff; no `TransitDriverStarts` for any `drtsyn_` route (the mobsim never saw them).
5. **Rejection fallback**: force rejections in the tiny scenario (for example `maxWaitTime` of a few seconds). Test: rejected agents arrive at their destination through a `drt_rejected` teleported leg; zero stuck-and-abort events; rejection counts written and equal to the number of rejection events.
6. **eqasim utility**: PT predictor handles `drt` legs and the expected rejection cost. Test: with r = 0, utility of a DRT-containing `pt` alternative equals the bus-coefficient formula by hand; with r > 0, it changes by exactly the expected-time difference; with `drtConstant` set, by exactly that constant.
7. **Feedback loop** on the full Fribourg scenario: Test: per-iteration CSVs written; fallback shares logged; convergence indicators for W and r decrease over about 20 iterations or the cause is understood.
8. **S1 run** (60 iterations, as for S0), then analysis of the indicators in section 5, per zone.

Euler cluster: reuse the repo's existing SLURM/launch setup for S0. Log memory use of the SwissRailRaptor rebuild each iteration.

### Implementation status (2026-12-04)
Done and tested locally (unit tests and a toy scenario, no simulation of the real scenario): stops (4.0), pseudo-schedule builder and pooled estimator, routing and leg rewrite (4.2), utility and fare including `PtPredictor` for drt legs (4.3, step 6), teleport on rejection with counts (4.4, step 5), start-up reroute of trips on the removed lines. Feedback loop (step 7) done on 2026-12-07: `DrtObservationCollector` and `DrtFeedbackListener`, tested on the toy scenario and in a local 3-iteration S1 run (see `DRT_IMPLEMENTATION_SUMMARY.md` section 5). Scripted for Euler, not run: S0a, S0b, S1 smoke, S1 with 60 iterations (`scripts/euler/`, see `NOTES_discovery.md` section 21). Open: the S1 run and its evaluation (step 8). All simulations run on Euler, started by the user.

## 8. Remaining defaults (change only if the user says so)

- Vehicle capacity: 8 (Uvrier used 4 and 11).
- Pooling: `poolIterations` 10, 4 coarse periods derived from the service of the removed lines, `minObs` 3, no smoothing.
- `waitQuantile` 0.75 (mean as alternative).
- Rejection penalty: factor 2.0 and 600 s fixed (placeholders; document final values).

## 9. Reference values (SmartShuttle Uvrier pilot, CarPostal and Mobility Lab Sion-Valais, final report of 2 June 2022)

For plausibility checks only. It is a 2-vehicle pilot over 165 operating days, with 44 survey responses (mostly invited students). The report does not describe the dispatch algorithm (vendor black box: Bestmile, then ioki).

| Item | Uvrier value |
| --- | --- |
| Stops | 17 virtual stops, about 150 m apart, mostly on 30 km/h roads |
| Fleet and capacity | 2 Navya Arma; 11 seats, cut to 4 passengers under COVID rules |
| Average speed | 14.95 km/h |
| Fleet availability | 63% (battery failures) |
| Demand | 548 trips, 853 passengers in 165 days; 1.55 passengers per trip |
| Average pickup delay | 2.05 min (Bestmile), 2.50 min (ioki) |
| Late-arrival cancellations | 3% |
| Arrival-time buffer | promised arrival padded by 15 min to protect train connections |
| Busiest stop | the rail station (Saint-Leonard) |
| Alternative mode (survey) | 81% walk, 12% car, 2% bike |

Uvrier stops were pre-booked for most trips, so its pickup delays are not comparable to immediate-request waits.

## 10. Do not

- Do not modify S0 baseline inputs or outputs.
- Do not put synthetic lines into the schedule the mobsim uses.
- Do not register `drt` as a standalone mode-choice alternative.
- Do not change the synthetic schedule or RAPTOR data during replanning.
- Do not leave rejected agents stuck; follow section 4.4 or report back.
- Do not hard-code values listed as parameters above; read them from the config so sweeps are possible later.
- Do not run sensitivity sweeps or change the fleet size or population sample before the user asks.
