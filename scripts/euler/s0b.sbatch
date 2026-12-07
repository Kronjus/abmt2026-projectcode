#!/bin/bash
#SBATCH --job-name=abmt-s0b
#SBATCH --output=%x-%j.log
# Resources (CPUs, memory, time, account) are not set here: submit.sh passes them from env.sh, so that all runs share them.
# Submit with:  scripts/euler/submit.sh s0b
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s0b fribourg_config_s0b.xml "$LAST_ITERATION_S0"
