#!/bin/bash
#SBATCH --job-name=abmt-s1town_smoke
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# Smoke run of S1 town-only (iterations 0 to 3) for the post-run checks of check_s1_smoke.py.
# Submit with:  scripts/euler/submit.sh s1town_smoke
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1town_smoke fribourg_config_s1town.xml
