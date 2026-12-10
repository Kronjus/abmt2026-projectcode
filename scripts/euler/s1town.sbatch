#!/bin/bash
#SBATCH --job-name=abmt-s1town
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# Full run of S1 town-only: DRT replaces line 533 (inside Avenches), line 540 stays a bus. Feedback loop as S1.
# Submit with:  scripts/euler/submit.sh s1town
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s1town fribourg_config_s1town.xml
