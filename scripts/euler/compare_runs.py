"""Compares the S0 variants with the old S0: mode shares and aggregate distances, deviation per main mode.

Reads output_trips.csv.gz of every run (the trips of the last iteration). Uses only the Python standard library, so it
runs on Euler as well as locally. A run directory is either the run folder of the Euler scripts (<run>/output/...) or
a MATSim output folder.

The criterion is on the mode shares: every main mode within --threshold percentage points (default 3) of the reference
shares. The reference shares are given as numbers (default: the old S0, car 43.8, car passenger 11.9, PT 8.8, walk 17.8,
bike 2.0, in percent of all trips). If --reference-dir is given, its trips are also used for the aggregate distances
(person-km and mean distance per trip) and for the exact reference shares in the printout.

If no variant meets the criterion the script says so: the constants must not be calibrated before the user is told.

Usage:
  python3 scripts/euler/compare_runs.py --reference-dir results/s0_old_60it/output \\
      --run S0a=results/s0a_60it/output --run S0b=results/s0b_60it/output
  (on Euler: --run S0a=$RUN_ROOT/r/s0a_60it_<MMDD-HHMM>; the naming is in env.sh)
"""
import argparse
import csv
import gzip
from collections import Counter, defaultdict
from pathlib import Path

MAIN_MODES = ["car", "car_passenger", "pt", "walk", "bike"]
DEFAULT_REFERENCE = "car=43.8,car_passenger=11.9,pt=8.8,walk=17.8,bike=2.0"


def trips_file(directory):
    base = Path(directory)
    for candidate in (base / "output" / "output_trips.csv.gz", base / "output_trips.csv.gz"):
        if candidate.exists():
            return candidate
    raise SystemExit(f"no output_trips.csv.gz in {directory}")


def load(directory):
    """Number of trips and travelled distance (m) per main mode."""
    count, distance = Counter(), defaultdict(float)
    with gzip.open(trips_file(directory), "rt", encoding="utf-8") as f:
        for row in csv.DictReader(f, delimiter=";"):
            mode = row["main_mode"]
            count[mode] += 1
            try:
                distance[mode] += float(row["traveled_distance"])
            except ValueError:
                pass
    return count, distance


def parse_shares(text):
    shares = {}
    for item in text.split(","):
        mode, value = item.split("=")
        shares[mode.strip()] = float(value)
    return shares


def share(count, mode):
    total = sum(count.values())
    return 100.0 * count[mode] / total if total else float("nan")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--reference-dir", help="run of the old S0, for the aggregate distances")
    ap.add_argument("--reference-shares", default=DEFAULT_REFERENCE, help="mode=percent,... of the reference")
    ap.add_argument("--run", action="append", default=[], help="NAME=directory")
    ap.add_argument("--threshold", type=float, default=3.0, help="percentage points")
    a = ap.parse_args()

    reference = parse_shares(a.reference_shares)
    ref_count, ref_distance = load(a.reference_dir) if a.reference_dir else (None, None)
    runs = {}
    for item in a.run:
        name, directory = item.split("=", 1)
        runs[name] = load(directory)

    print(f"Criterion: every main mode within {a.threshold} percentage points of the reference shares")
    print("Reference shares: " + ", ".join(f"{m} {reference[m]:.1f}" for m in MAIN_MODES if m in reference))
    print()

    # shares and deviations
    header = f"{'mode':15s} {'reference':>10s}"
    for name in runs:
        header += f" | {name + ' share':>12s} {'dev. pp':>8s}"
    print(header)
    flagged = defaultdict(list)
    for mode in MAIN_MODES:
        line = f"{mode:15s} {reference.get(mode, float('nan')):9.2f}%"
        for name, (count, _) in runs.items():
            s = share(count, mode)
            deviation = s - reference.get(mode, float("nan"))
            line += f" | {s:11.2f}% {deviation:+8.2f}"
            if abs(deviation) > a.threshold:
                flagged[name].append(f"{mode} {deviation:+.2f} pp")
        print(line)
    print(f"{'all trips':15s} {'':>10s}" + "".join(f" | {sum(c.values()):12d} {'':>8s}" for c, _ in runs.values()))

    # aggregate distances
    print()
    print("Aggregate distances (person-km, and mean km per trip)")
    header = f"{'mode':15s}"
    if ref_count:
        header += f" | {'reference':>10s} {'km/trip':>8s}"
    for name in runs:
        header += f" | {name:>10s} {'diff %':>8s} {'km/trip':>8s}"
    print(header)
    for mode in MAIN_MODES:
        line = f"{mode:15s}"
        if ref_count:
            line += f" | {ref_distance[mode] / 1000:10.0f} {ref_distance[mode] / 1000 / max(1, ref_count[mode]):8.2f}"
        for name, (count, distance) in runs.items():
            km = distance[mode] / 1000
            diff = 100.0 * (distance[mode] - ref_distance[mode]) / ref_distance[mode] if ref_count and ref_distance[mode] else float("nan")
            line += f" | {km:10.0f} {diff:+8.1f} {km / max(1, count[mode]):8.2f}"
        print(line)

    # verdict
    print()
    meeting = []
    for name in runs:
        if flagged[name]:
            print(f"{name}: NOT within {a.threshold} pp: " + ", ".join(flagged[name]))
        else:
            print(f"{name}: all main modes within {a.threshold} pp of the reference")
            meeting.append(name)
    if runs and not meeting:
        print()
        print("NEITHER variant meets the criterion. Do not calibrate any constants before the user has been told.")
    elif meeting:
        print()
        print("Variants within the criterion: " + ", ".join(meeting))


if __name__ == "__main__":
    main()
