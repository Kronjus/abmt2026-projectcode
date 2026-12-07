#!/bin/bash
#SBATCH --job-name=abmt-s1_smoke
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# S1 smoke run (iterations 0 to 3, feedback loop on) for the post-run checks of check_s1_smoke.py.
# Submit with:  scripts/euler/submit.sh s1_smoke
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1_smoke fribourg_config_s1.xml
