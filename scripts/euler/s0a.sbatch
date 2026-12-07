#!/bin/bash
#SBATCH --job-name=abmt-s0a
# Job name, log file, resources and mail are set by submit.sh from env.sh, so that all runs share them.
# Baseline S0a without DRT: migrated mode parameters with the new PT-quality terms at 0 (the parameters of S1).
# Submit with:  scripts/euler/submit.sh s0a
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/common.sh"
run_variant s0a fribourg_config_s0a.xml
