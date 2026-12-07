#!/bin/bash
#SBATCH --job-name=abmt-s0a
#SBATCH --output=%x-%j.log
# Resources (CPUs, memory, time, account) are not set here: submit.sh passes them from env.sh, so that all runs share them.
# Submit with:  scripts/euler/submit.sh s0a
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s0a fribourg_config_s0a.xml "$LAST_ITERATION_S0"
