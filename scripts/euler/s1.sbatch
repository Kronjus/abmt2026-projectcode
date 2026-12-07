#!/bin/bash
#SBATCH --job-name=abmt-s1
#SBATCH --output=%x-%j.log
# Full S1 run on the real Fribourg scenario: DRT inside PT with the feedback loop (the DRT requests of each iteration
# feed the pseudo schedule and the expectations of the next one), 60 iterations like S0a and S0b.
# Events and plans are written in the first and the last iteration, for the analysis notebook and the checks.
# Resources are not set here (see env.sh). Submit with:  scripts/euler/submit.sh s1
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1 fribourg_config_s1.xml "$LAST_ITERATION_S1" \
	--config:controller.writeEventsInterval "$LAST_ITERATION_S1" \
	--config:controller.writePlansInterval "$LAST_ITERATION_S1"
