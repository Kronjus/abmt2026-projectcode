# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

A fork of `eqasim-java` (MATSim extensions + scenario tooling) used for the ABMT 2026 project on the Fribourg 10 % scenario. Current branch work (`drt-implementation`) adds **DRT inside public transport** for Avenches: bus lines 533/540 are replaced by an on-demand fleet that agents reach only as legs of `pt` trips. Read before touching DRT code:

- `DRT_in_PT_Avenches_SPEC.md` — the spec, including decisions already taken by the user (do not re-ask) and a "Do not" list (section 10).
- `NOTES_discovery.md` — verified findings about the MATSim/eqasim APIs in this repo, decisions and numbers.
- `DRT_IMPLEMENTATION_SUMMARY.md` — what was built, how it was tested, open items.

Requires **JDK 25** and **MATSim 2026.0**. `docs/new_matsim.md` lists API changes and MATSim classes overridden in this repo (some `org.matsim.*` and `ch.sbb.matsim.*` packages under `core/src` shadow upstream classes on purpose).

## Build and test

```bash
mvn -B test -Dmatsim.preferLocalDtds=true                               # all tests (what CI runs)
mvn -B test -pl switzerland -am -Dtest=TestDrtLegPricing -Dsurefire.failIfNoSpecifiedTests=false   # single test class
mvn -B test -pl switzerland -am -Dtest='org.eqasim.switzerland.ch_cmdp.drtpt.*' -Dsurefire.failIfNoSpecifiedTests=false   # one package
mvn -B package -DskipTests -Pstandalone -pl core,switzerland -Dmatsim.preferLocalDtds=true          # shaded jar -> switzerland/target/switzerland.jar
```

- Surefire passes `--add-opens` flags needed on Java 25; Guice is the unshaded `classes` artifact plus an explicit ASM for the same reason. Don't "simplify" these away.
- The Rust PT router bundling (`RustRouterBundler`, exec plugin) is skipped by default; the `standalone`/`rust-router` profiles enable it and need `cargo`. Builds work without Rust.
- Python helper tests are plain scripts: `python3 scripts/euler/test_compare_runs.py`, `python3 scripts/euler/test_check_s1_smoke.py`.

## Running simulations

Entry point: `org.eqasim.switzerland.ch_cmdp.RunSimulation --config-path <config.xml>` (relative scenario paths resolve against the config; `--use-dsim true` switches to DSim, see `docs/dsim.md`).

**Real-scenario simulations run on the ETH Euler cluster and are started by the user — do not launch them locally.** Local runs are limited to unit tests and toy scenarios. Euler tooling lives in `scripts/euler/`: `env.sh` is the single source of run settings; `build_dist.sh` builds `dist/` locally; `submit.sh <s0a|s0b|s1|s1_smoke> [--dry-run]` runs on Euler. Naming (in `env.sh`): run name `<variant>_<last iteration>it_seed<seed>` (`SEED=<n>`, default 518745; `submit_seed.sh <seed>` submits S0a and S1), run dir `$RUN_ROOT/r/<run name>_<MMDD-HHMM>`, locally `results/<run name>/output`. Never modify S0 baseline inputs/outputs under `data/` (`data/` is gitignored and local only).

## Architecture

Maven multi-module: `core` (generic eqasim) and `switzerland` (Swiss scenario, depends on `core`).

- **core** (`org.eqasim.core`): `EqasimConfigurator`-based setup, discrete mode choice (estimators/predictors/cost models wired through Guice modules), analysis readers/writers, network/demand calibration, routing speedups (`routing/speedy`, `raptor`), scenario cutter, VDF. Docs for most components are in `docs/*.md`.
- **switzerland**: three variants — `ch` (older Swiss model), `zurich`, and **`ch_cmdp`** (the one this project uses; prefer `ch_cmdp` over `ch`). `ch_cmdp/SwitzerlandConfigurator` registers all modules; mode choice follows the eqasim pattern `variables → predictors → estimators` with costs under `mode_choice/costs` (PT fares via `SwissPtRoutePredictor` + `SwissPtCostModel`).
- **`ch_cmdp/drtpt`** (active only when a `drtPt` config module is present, so S0 runs are unaffected):
  - The router sees a *pseudo-schedule*: synthetic lines `drtsyn_<from>_<to>` (headway = expected wait W, ride time = expected T) added to a *routing copy* of the schedule; SwissRailRaptor is rebuilt from it at each iteration start (`DrtPtRoutingData`, `DrtPtRaptorFactory`).
  - `DrtLegRewriter` turns legs on synthetic routes into real `drt` legs; the mobsim only ever sees the real schedule plus the DRT fleet.
  - A trip of only `drt` legs still has main mode `pt` (`DrtPtModule`). `drt` is never a standalone mode-choice alternative.
  - Utility uses `(1-r)·W` wait and `(1-r)·T + r·T_reject` in-vehicle time; DRT legs are priced like the replaced bus stop pair (stop ids start with the anchor's UIC number for fare-zone lookup — don't rename them).
  - Rejected requests become teleported `drt_rejected` legs (`RejectionFallbackPassengerEngine`); agents must never be left stuck.
  - Invariants: never put synthetic lines into `scenario.getTransitSchedule()`; never mutate the synthetic schedule/RAPTOR data during (multithreaded) replanning; read all tunables from `DrtPtConfigGroup`, don't hard-code.
- `scripts/drtpt/` — Python input preparation and parameter fitting; migrated mode parameters live in `data/Fribourg_10pct/migrated/` (S0a = new PT-quality terms at zero, S0b = fitted terms).

## Conventions

- Conventional Commits (CI validates PR titles; release-please generates the changelog), e.g. `feat(drtpt): …`, `fix(cutter): …`.
- Capacity factors follow the sample-size rule (flow = s, storage = s^0.75), enforced in the configurator.
