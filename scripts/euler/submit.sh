#!/bin/bash
# Submit helper. You run it on Euler:   [SEED=<n>] scripts/euler/submit.sh s0a | s0b | s1_smoke | s1  [--dry-run]
# SEED (default 518745, see env.sh) is the only setting that may differ between runs of a variant; it is in the run
# name and in meta/run.txt. scripts/euler/submit_seed.sh submits S0a and S1 with one seed.
# Names: see env.sh (run name <variant>_<last iteration>it_seed<seed>, run dir r/<run name>_<MMDD-HHMM>, job abmt-<run name>).
# --dry-run checks everything and prints the sbatch command without submitting.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
export ABMT_SCRIPTS="$HERE"
source "$HERE/env.sh"

variant="${1:-}"
dry="${2:-}"
script="$HERE/${variant}.sbatch"
[ -n "$variant" ] && [ -f "$script" ] || { echo "usage: [SEED=<n>] $0 s0a|s0b|s1_smoke|s1|s1town_smoke|s1town [--dry-run]"; exit 1; }
[ -n "${SCRATCH:-}" ] || { echo "SCRATCH is not set"; exit 1; }
[ -d "$DATA_DIR" ] || { echo "scenario data not found: $DATA_DIR"; exit 1; }
[ -f "$DIST_DIR/$JAR_NAME" ] || { echo "jar not found: $DIST_DIR/$JAR_NAME (run scripts/euler/build_dist.sh locally and upload dist/)"; exit 1; }

name="$(run_name "$variant")"
stamp="$(date +%m%d-%H%M)"
export RUN_DIR="$RUN_ROOT/r/${name}_${stamp}"

args=(--job-name="abmt-$name" --output="abmt-$name-%j.log" --mail-type="$MAIL_TYPE"
      --cpus-per-task="$CPUS" --mem-per-cpu="$MEM_PER_CPU" --time="$TIME_LIMIT" --chdir="$RUN_ROOT/logs"
      --export="ALL,ABMT_SCRIPTS=$HERE,RUN_DIR=$RUN_DIR,SEED=$SEED")
[ -n "$EULER_ACCOUNT" ] && args+=(--account="$EULER_ACCOUNT")
[ -n "$MAIL_USER" ] && args+=(--mail-user="$MAIL_USER")
# set by submit_chain.sh: start only after that job succeeded, and cancel this one if it did not
[ -n "${AFTER_JOB:-}" ] && args+=(--dependency="afterok:$AFTER_JOB" --kill-on-invalid-dep=yes)

echo "run: $name   seed: $SEED   run directory: $RUN_DIR   mail: $MAIL_TYPE to ${MAIL_USER:-the default address of ${USER:-your account}}"
echo "when done, download $RUN_DIR/output/ to results/$name/output"
if [ "$dry" = "--dry-run" ]; then
	echo "sbatch ${args[*]} $script"
else
	mkdir -p "$RUN_DIR" "$RUN_ROOT/logs"
	sbatch "${args[@]}" "$script"
fi
