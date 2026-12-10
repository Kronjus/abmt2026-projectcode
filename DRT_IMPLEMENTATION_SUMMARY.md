# DRT in PT for Avenches: summary of the implementation

Branch `drt-implementation`. Entry point: `org.eqasim.switzerland.ch_cmdp.RunSimulation`.
Full detail: `DRT_in_PT_Avenches_SPEC.md` (the spec) and `NOTES_discovery.md` (findings, decisions, numbers).

## 1. What we want to achieve

Replace the two underused bus lines of Avenches (533 and 540) by one shared fleet of on-demand vehicles (DRT) that is
**part of public transport**, not a separate mode:

- Agents do not choose "drt". They choose `pt`, and a `pt` trip may contain a `drt` leg where the old bus used to run.
- The mode-choice model keeps its structure. It only needs an expected wait, in-vehicle time and rejection risk for DRT.
- The 10 % synthetic population stays as it is. The fleet starts small (3 vehicles) and no sweeps are run yet.

The research core is a **pseudo-schedule**: for every ordered pair of DRT stops the router sees a synthetic line whose
headway is the expected wait W and whose ride time is the expected travel time T. W, T and the rejection rate r are
estimated from what the DRT actually did in earlier iterations (pooled over 10 iterations). That closes the loop between
the mobsim and the mode choice without making DRT an alternative of its own.

Scenarios: **S0** = baseline without DRT (two parameter variants, S0a and S0b), **S1** = with DRT.

## 2. What was built (all in `switzerland/.../ch_cmdp/drtpt/`, active only with a `drtPt` config module, so S0 is unaffected)

| Area | Classes | What it does |
|---|---|---|
| Config | `DrtPtConfigGroup`, `AdaptConfigForDrtPt` | Every tunable value in one config group. A tool writes the S1 config. |
| DRT stops | `GenerateDrtStops`, `DrtStopGenerator`, `DrtStopGroups` | Generates 94 virtual stops like the Uvrier SmartShuttle pilot (about 150 m spacing, former bus stops and schools as anchors, 13 destination stops, 4 marked as needing a sign). Writes a summary, including the 5 clusters that could not be served. |
| Scenario preparation | `PrepareDrtPtScenario` | Removes lines 533/540 from the mobsim schedule, writes the removed-lines list and the removed transfer times, the fleet and the S1 inputs. |
| Pseudo-schedule | `SyntheticScheduleBuilder`, `PooledDrtEstimator`, `FreeFlowTimes` | Builds the synthetic lines `drtsyn_<from>_<to>` (8,454 lines, about 760,860 departures a day at the prior), deterministic phase per pair, padding at the rail station. The estimator pools observations and falls back from pair to group-period to group to all to prior. |
| Routing | `DrtPtRoutingData`, `DrtPtRaptorFactory`, `DrtLegRewriter`, `DrtLegs` | SwissRailRaptor is rebuilt at each iteration start from a routing copy (real schedule plus synthetic lines). Legs on synthetic routes are rewritten into real `drt` legs. The mobsim never sees a synthetic line. |
| Main mode | `DrtPtModule`, `RoutingModeAnalysisModule` | A trip made only of `drt` legs stays a `pt` trip (routing-mode main-mode identifier). The analysis outputs of every `ch_cmdp` run, S0 included, label trips by routing mode, so S0 and S1 are labelled alike. |
| Utility and fare | `SwissDrtPtPredictor`, `DrtPtVariables`, `DrtPtExpectations`, `DrtExpectations`, `DrtPtModeChoiceModule` | `PtPredictor` handles drt legs: expected wait `(1-r)·W`, in-vehicle `(1-r)·T + r·T_reject`, a constant per drt leg. The fare is that of the bus stop pair it replaces, plus an optional surcharge. |
| Rejection fallback | `RejectionFallbackPassengerEngine`, `DrtPtQSimModule`, `DrtRejectionStats` | A rejected request does not leave the agent stuck: the leg becomes a teleported `drt_rejected` leg with time `factor × unshared + fixed`. Rejections are counted per origin group, period and distance class. |
| Start-up reroute | `DrtPtStartupReroute` | Before the first mobsim, trips whose plan uses a route not in the mobsim schedule (the removed lines, 61 PT legs a day in the sample) are rerouted over the routing copy. The population file is not edited. |
| Diagnostics | `DrtUtilisationHandler`, listeners in `DrtPtModule` | Per iteration: `drt_utilisation.csv` (requests, rides, occupancy, idle share, waits, stuck agents), `drt_rejections.csv`, `drt_startup_reroute.csv`, rebuild times. |

Edits to existing files (6): `SwitzerlandConfigurator` (registers the DRT-PT modules and the capacity rule),
`RunSimulation` and `RunVDFSimulation`, `SwissPtCostModel` (drt leg pricing), `SwissPtDetailedUtilityEstimator`
(drt constant), `SwissPtRoutePredictor`.

Mode parameters (`data/Fribourg_10pct/migrated/`): stale parameters migrated, the four removed service terms dropped, new
PT-quality terms added. Two S0 variants: **S0a** with the new terms at zero, **S0b** with the fitted terms. Capacity
factors follow the sample-size rule (flow 0.1, storage 0.1^0.75).

## 3. Euler tooling (`scripts/euler/`)

All simulations run on Euler and are started by the user. Nothing here was submitted or run on the real scenario.

- `env.sh`: the single source of run settings (seed, capacity, Java module, memory, CPUs, threads), sourced by every job.
- Naming, the same everywhere (defined in `env.sh`): variant `s0a | s0b | s1 | s1_smoke`; run name
  `<variant>_<last iteration>it_seed<seed>` (e.g. `s0a_60it_seed518745`; `SEED=<n>` in the shell, default 518745; the first runs are `s0a_60it`, `s1_60it`); SLURM job `abmt-<run name>`; run directory
  `$RUN_ROOT/r/<run name>_<MMDD-HHMM>`; locally `results/<run name>/output` (gitignored). The old S0 reference is
  `results/s0_old_60it/output`.
- Settings shared by every run (`common.sh`): seed, threads, capacity factors, events and plans written at the last
  iteration, and the mobsim start settings DVRP requires in S1 (`qsim.startTime 00:00:00`,
  `simStarttimeInterpretation onlyUseStarttime`, `delayInstantTeleportationArrivals true`), so S0 and S1 simulate alike.
- E-mail from SLURM when a job ends (also after a timeout) or fails (`MAIL_TYPE=END,FAIL`), to the address of the
  submitting Euler account, or to `MAIL_USER` if set in the shell.
- `common.sh`, `s0a.sbatch`, `s0b.sbatch`, `s1_smoke.sbatch`, `s1.sbatch`, `submit.sh`, `build_dist.sh`: per-run directory under
  `$SCRATCH`, with jar, config copy, output, git describe and SHA256 of config, jar and inputs.
- `compare_runs.py`: S0a and S0b against the old S0 reference (car 43.8, car passenger 11.9, PT 8.8, walk 17.8,
  bike 2.0), deviation per mode, criterion within 3 percentage points.
- `check_s1_smoke.py`: post-run checks of the S1 smoke run.

Assumed and to be filled in by the user: SLURM account (empty), time limit 06:00:00, memory 2000M per CPU with 12 CPUs,
Euler module names `stack/2024-06 openjdk/25` (unverified). Needs Java 25 or later.

## 4. How it was tested (locally only: unit tests and a toy scenario)

116 tests pass in the DRT, mode-choice and capacity-rule classes. The toy scenario (a road of 3 km, a train, 4 DRT stops,
a few agents) runs through the real controller and the real DRT module:

- drt legs inside pt trips are served, with routing mode `pt`, and the mobsim never sees a synthetic line;
- forced rejections give teleported `drt_rejected` legs, counts equal the events, zero stuck agents (control run without
  the fallback: every rejected agent is stuck);
- the start-up reroute handles stale routes: all rerouted, none left in any plan;
- four iterations with `ReRoute`, `ChangeSingleTripMode` and `SelectExpBeta` accept drt legs inside pt trips with no
  intermodal configuration.

Not tested: the real scenario, and eqasim's discrete mode choice with the full `ch_cmdp` configuration. The Euler smoke
run is the first test of those.

## 5. Plan and open items

1. (S0a and S0b have been run.) Run S0a and S0b on Euler, compare with `compare_runs.py`. If neither is within 3 pp, tell the user before calibrating
   any constants.
2. (Done.) Run the S1 smoke job (iterations 0 to 3, now with the feedback loop), then `check_s1_smoke.py`.
3. Step 7, done (2026-12-07): `DrtObservationCollector` turns the DRT events of an iteration into estimator
   observations; `DrtFeedbackListener` adds them to `PooledDrtEstimator` at the next iteration start (respecting
   `freezeAfterIteration`) and rebuilds the routing copy from its W and T; the utility reads the same estimator. Outputs:
   `drt_observations.csv`, `drt_pseudo_convergence.csv`, `drt_pseudo_cells_iter<k>.csv`,
   `drt_pseudo_schedule_iter<k>.csv.gz`. Tested on the toy scenario (`TestDrtPtFeedback`) and in a local 3-iteration
   S1 run: W moved from the prior 300 s to 450 to 1000 s per cell, mean |dW| 451 s then 108 s. The spec's convergence
   check over about 20 iterations is part of the Euler run. Not built: the analysis-only fleet-state log
   `drt_request_state_iter<k>.csv`.
4. Step 8, done for seed 518745: full S1 run (`s1.sbatch`, 60 iterations) and evaluation
   (`scripts/drtpt/analyse_s1.ipynb`). No fleet-size sweeps until the user asks.
   The first S1 run had a routing bug (all links free in `FreeFlowTimes`, fixed in `06f28e5`) and was re-run on
   2026-12-10 (`results/s1_60it_seed518745`): 122.5 DRT requests and 108 rides per day (last 10 iterations), 11.7 %
   rejected, mean wait 5.8 min; PT share 7.93 % (S0a 7.94 %), PT change in the DRT area beyond the canton -0.91 pp.
   Replicated with ten seeds per variant: PT trips in the DRT area 357 (S0a) -> 308 (S1), change -49 +/- 5 (sd),
   -0.89 +/- 0.10 pp; 118.5 DRT requests per day, 12.4 % rejected, mean wait 6.1 min (final iteration).
   Details: `NOTES_discovery.md` sections 22.4 and 23. How to run: `docs/euler_runbook.md`.

Commands:

```
scripts/euler/build_dist.sh                       # local, then upload dist/ and data/Fribourg_10pct to $RUN_ROOT
scripts/euler/submit.sh s0a --dry-run             # on Euler
scripts/euler/submit.sh s0a
scripts/euler/submit.sh s0b
scripts/euler/submit.sh s1_smoke
scripts/euler/submit.sh s1                        # 60 iterations with the feedback loop
rsync -a euler:$RUN_ROOT/r/s0a_60it_<MMDD-HHMM>/output/ results/s0a_60it/output/   # locally, per run
python3 scripts/euler/compare_runs.py --reference-dir results/s0_old_60it/output --run S0a=results/s0a_60it/output --run S0b=results/s0b_60it/output --threshold 3
python3 scripts/euler/check_s1_smoke.py results/s1_smoke_3it/output
scripts/drtpt/analyse_s1.ipynb                    # S1 against S0a (results/s1_60it_seed518745, results/s0a_60it)
```

## 6. Disclosure

An early local S0 launch (a mistake, since runs belong on Euler) overwrote `data/Fribourg_10pct/run_config.xml`. The
previous content could not be restored. The file is only MATSim's copy of the last run's config, and nothing reads it.
