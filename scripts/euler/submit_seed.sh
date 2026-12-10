#!/bin/bash
# Submits one replication: S0a and S1 with the same seed, everything else as in env.sh (identical to the first runs).
# You run it on Euler:   scripts/euler/submit_seed.sh <seed> [--dry-run]
# The fixed replication seeds are REPLICATION_SEEDS in env.sh (2nd seed 271828, 3rd seed 314159):
#   scripts/euler/submit_seed.sh 271828 --dry-run   then without --dry-run
#   scripts/euler/submit_seed.sh 314159 --dry-run   (3rd seed, optional)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
seed="${1:-}"
dry="${2:-}"
[[ "$seed" =~ ^[0-9]+$ ]] || { echo "usage: $0 <seed> [--dry-run]"; exit 1; }
[ -z "$dry" ] || [ "$dry" = "--dry-run" ] || { echo "usage: $0 <seed> [--dry-run]"; exit 1; }
for variant in s0a s1; do
	SEED="$seed" bash "$HERE/submit.sh" "$variant" $dry
done
