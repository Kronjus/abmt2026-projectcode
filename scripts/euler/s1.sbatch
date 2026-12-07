#!/bin/bash
#SBATCH --job-name=abmt-s1
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# Full S1 run: DRT inside PT with the feedback loop (the DRT requests of each iteration feed the pseudo schedule
# and the expectations of the next one).
# Submit with:  scripts/euler/submit.sh s1
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1 fribourg_config_s1.xml
