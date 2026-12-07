#!/bin/bash
# The single source of the settings of every Euler run (S0a, S0b, S1). All scripts source this file, so that the
# variants cannot drift apart. Change a value HERE, never in one script, and never for only one variant.
#
# Layout under $RUN_ROOT (short paths on purpose), created by you / the scripts:
#   $RUN_ROOT/data/    the Fribourg_10pct scenario folder (upload it as it is, including drt_s1_inputs/ and migrated/)
#   $RUN_ROOT/dist/    jar, GIT_DESCRIBE, JAR.sha256 (made locally by scripts/euler/build_dist.sh, then uploaded)
#   $RUN_ROOT/r/       one directory per run: jar/ config/ meta/ output/ run.log
#   $RUN_ROOT/logs/    the SLURM logs

# ===== FILL IN OR CHECK. The defaults are assumptions, see NOTES_discovery.md section 21 =====
: "${EULER_ACCOUNT:=}"                 # SLURM account / share (--account). Empty: no account is passed.
: "${TIME_LIMIT:=06:00:00}"            # wall time per run. The old S0 needed about 62 s per iteration on 12 cores
                                       # (60 iterations: about 1 h); the limit leaves room for a slower node and S1.
: "${MEM_PER_CPU:=2000M}"              # memory per CPU, 24 GB in total with 12 CPUs
: "${EULER_MODULES:=stack/2024-06 openjdk/25}"   # ASSUMED module names, check with `module avail openjdk`. Java 25 or later.
: "${RUN_ROOT:=${SCRATCH:-}/abmt}"     # working directory, under $SCRATCH

# ===== identical for S0a, S0b and S1: do not override per run =====
CPUS=12                                # CPUs per task. The old S0 ran on 12 cores.
THREADS=12                             # global.numberOfThreads, used for the replanning
QSIM_THREADS=12                        # qsim.numberOfThreads
JAVA_XMX=12g                           # JVM heap (the old S0 used 8g; the same value for all runs)
JAVA_MIN_MAJOR=25                      # the code is compiled for Java 25
RANDOM_SEED=518745                     # global.randomSeed, the seed of the baseline config
FLOW_CAP_FACTOR=0.1                    # qsim.flowCapacityFactor = sample size
STORAGE_CAP_FACTOR=0.1778279410038923  # qsim.storageCapacityFactor = 0.1^0.75 (SwitzerlandConfigurator.applySampleSizeRule)
LAST_ITERATION_S0=60                   # iterations of S0a and S0b
S1_SMOKE_LAST_ITERATION=3              # S1 smoke run: iterations 0 to 3 (4 iterations)
LAST_ITERATION_S1=60                   # full S1 run with the feedback loop, the same length as S0a and S0b
JAR_NAME=switzerland-2.0.0.jar

DATA_DIR="$RUN_ROOT/data"
DIST_DIR="$RUN_ROOT/dist"
