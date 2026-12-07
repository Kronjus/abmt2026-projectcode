#!/bin/bash
#SBATCH --job-name=abmt-s1smoke
#SBATCH --output=%x-%j.log
# S1 smoke run on the real Fribourg scenario: DRT in the routing, fixed (prior) pseudo schedule, no feedback.
# Events and plans are written in the first and the last iteration, for the post-run checks.
# Resources are not set here (see env.sh). Submit with:  scripts/euler/submit.sh s1_smoke
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1_smoke fribourg_config_s1.xml "$S1_SMOKE_LAST_ITERATION" \
	--config:controller.writeEventsInterval "$S1_SMOKE_LAST_ITERATION" \
	--config:controller.writePlansInterval "$S1_SMOKE_LAST_ITERATION"
