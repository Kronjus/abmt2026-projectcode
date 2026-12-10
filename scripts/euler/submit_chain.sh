#!/bin/bash
# Submits a smoke run and the full run behind it, so that nothing has to be watched. You run it on Euler:
#   [SEED=<n>] scripts/euler/submit_chain.sh s1|s1town
# The full run starts only if the smoke job ends with exit code 0 AND check_s1_smoke.py passes on its output (the result
# is in meta/smoke_check.txt of the full run). Otherwise it does not simulate; a mail reports the failed or cancelled job.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
variant="${1:-}"
case "$variant" in
	s1|s1town) ;;
	*) echo "usage: [SEED=<n>] $0 s1|s1town"; exit 1 ;;
esac

smoke="$(unset AFTER_JOB SMOKE_RUN_DIR; bash "$HERE/submit.sh" "${variant}_smoke")"
echo "$smoke"
job="$(sed -n 's/^Submitted batch job \([0-9]*\).*/\1/p' <<< "$smoke")"
dir="$(sed -n 's/.*run directory: \(.*\)   mail:.*/\1/p' <<< "$smoke")"
[ -n "$job" ] && [ -n "$dir" ] || { echo "could not read the smoke job id or run directory, full run not submitted"; exit 1; }

AFTER_JOB="$job" SMOKE_RUN_DIR="$dir" bash "$HERE/submit.sh" "$variant"
