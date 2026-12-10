#!/bin/bash
# The single source of the settings of every Euler run (S0a, S0b, S1). All scripts source this file, so that the
# variants cannot drift apart. Change a value HERE, never in one script, and never for only one variant.
#
# Layout under $RUN_ROOT (short paths on purpose), created by you / the scripts:
#   $RUN_ROOT/data/    the Fribourg_10pct scenario folder (upload it as it is, including drt_s1_inputs/ and migrated/)
#   $RUN_ROOT/dist/    jar, GIT_DESCRIBE, JAR.sha256 (made locally by scripts/euler/build_dist.sh, then uploaded)
#   $RUN_ROOT/r/       one directory per run: jar/ config/ meta/ output/ run.log
#   $RUN_ROOT/logs/    the SLURM logs
#
# Naming (the same everywhere):
#   variant     s0a | s0b | s1 | s1_smoke | s1town | s1town_smoke   the job script <variant>.sbatch and the argument of submit.sh
#   seed        SEED=<n> in the shell, default 518745 (the seed of the baseline config), see RANDOM_SEED below
#   run name    <variant>_<last iteration>it_seed<seed>   e.g. s0a_60it_seed518745 (run_name below). Runs made
#               before the seed was in the name are s0a_60it, s0b_60it, s1_60it (all seed 518745).
#   SLURM job   abmt-<run name>                      log: $RUN_ROOT/logs/abmt-<run name>-<job id>.log
#   run dir     $RUN_ROOT/r/<run name>_<MMDD-HHMM>   one per submission, never reused
#   locally     results/<run name>/output            download of <run dir>/output/ (results/ is gitignored)

# ===== FILL IN OR CHECK. The defaults are assumptions, see NOTES_discovery.md section 21 =====
: "${EULER_ACCOUNT:=}"                 # SLURM account / share (--account). Empty: no account is passed.
: "${TIME_LIMIT:=06:00:00}"            # wall time per run. The old S0 needed about 62 s per iteration on 12 cores
                                       # (60 iterations: about 1 h); the limit leaves room for a slower node and S1.
: "${MEM_PER_CPU:=2000M}"              # memory per CPU, 24 GB in total with 12 CPUs
: "${EULER_MODULES:=stack/2024-06 openjdk/25}"   # ASSUMED module names, check with `module avail openjdk`. Java 25 or later.
: "${RUN_ROOT:=${SCRATCH:-}/abmt}"     # working directory, under $SCRATCH
: "${MAIL_USER:=}"                     # e-mail for job notifications. Empty: SLURM's default, the address of the
                                       # submitting Euler account (<user>@ethz.ch). Set it in your shell, not here.
MAIL_TYPE=END,FAIL                     # a mail when a job ends (also after a timeout, the state is in the subject) or fails

# ===== identical for S0a, S0b and S1: do not override per run =====
CPUS=12                                # CPUs per task. The old S0 ran on 12 cores.
THREADS=12                             # global.numberOfThreads, used for the replanning
QSIM_THREADS=12                        # qsim.numberOfThreads
JAVA_XMX=12g                           # JVM heap (the old S0 used 8g; the same value for all runs)
JAVA_MIN_MAJOR=25                      # the code is compiled for Java 25
: "${SEED:=518745}"                    # global.randomSeed. Default: the seed of the baseline config (first runs).
                                       # The only setting that may differ between runs of a variant: set SEED=<n>
                                       # in the shell for a replication (submit.sh passes it on to the job).
[[ "$SEED" =~ ^[0-9]+$ ]] || { echo "SEED must be a non-negative integer, not '$SEED'" >&2; return 1 2>/dev/null || exit 1; }
RANDOM_SEED="$SEED"
REPLICATION_SEEDS="271828 314159 141421 161803 173205 223606 264575 577215 662607"
                                       # the fixed seeds of the replications of S0a and S1: with 518745, ten seeds
                                       # per variant (submit_seed.sh <seed>, see NOTES_discovery.md)
FLOW_CAP_FACTOR=0.1                    # qsim.flowCapacityFactor = sample size
STORAGE_CAP_FACTOR=0.1778279410038923  # qsim.storageCapacityFactor = 0.1^0.75 (SwitzerlandConfigurator.applySampleSizeRule)
LAST_ITERATION_S0=60                   # iterations of S0a and S0b
LAST_ITERATION_S1=60                   # full S1 run with the feedback loop, the same length as S0a and S0b
LAST_ITERATION_S1_SMOKE=3              # S1 smoke run: iterations 0 to 3 (4 iterations)
# Mobsim start settings that DVRP requires in S1, applied to every run so that S0 and S1 simulate the day alike
QSIM_START_TIME=00:00:00                           # qsim.startTime
QSIM_START_INTERPRETATION=onlyUseStarttime         # qsim.simStarttimeInterpretation
QSIM_DELAY_INSTANT_TELEPORT_ARRIVALS=true          # qsim.delayInstantTeleportationArrivals
JAR_NAME=switzerland-2.0.0.jar

DATA_DIR="$RUN_ROOT/data"
DIST_DIR="$RUN_ROOT/dist"

# last_iteration <variant>: the last iteration of a variant
last_iteration() {
	case "$1" in
		s0a|s0b) echo "$LAST_ITERATION_S0" ;;
		s1|s1town) echo "$LAST_ITERATION_S1" ;;
		s1_smoke|s1town_smoke) echo "$LAST_ITERATION_S1_SMOKE" ;;
		*) return 1 ;;
	esac
}

# run_name <variant>: <variant>_<last iteration>it_seed<seed>, the name of the run everywhere (job, run dir, results
# folder), so that runs with different seeds cannot be confused
run_name() {
	local last
	last=$(last_iteration "$1") || return 1
	echo "${1}_${last}it_seed${RANDOM_SEED}"
}
