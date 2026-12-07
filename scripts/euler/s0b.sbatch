#!/bin/bash
#SBATCH --job-name=abmt-s0b
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# Baseline S0b without DRT: migrated mode parameters with the fitted PT-quality terms.
# Submit with:  scripts/euler/submit.sh s0b
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s0b fribourg_config_s0b.xml
