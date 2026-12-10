#!/usr/bin/env python3
"""Seed-to-seed spread of the S1 effect. Reads existing output folders only (no simulation).

usage: seed_spread.py --s0a DIR [DIR ...] --s1 DIR [DIR ...] [--csv FILE]
  e.g. seed_spread.py --s0a results/s0a_60it results/s0a_60it_seed271828 \
                      --s1  results/s1_60it  results/s1_60it_seed271828

The S0a and S1 runs are paired by their seed (meta/run.txt, else output_config.xml); every seed needs both.
Per seed and as mean / standard deviation / min / max over the seeds:
  - PT trips in the DRT area (the trip starts or ends within 500 m of a DRT stop), S0a and S1, and the change
    (trips and percentage points of the area PT share)
  - the mode shares in the DRT area, S0a and S1
  - the DRT KPIs of S1 (final iteration): requests, rejection rate, mean wait
With two seeds the standard deviation rests on two values: read it as a range, not as a confidence interval.
"""
import argparse
import sys
from pathlib import Path

import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_outputs as ro  # noqa: E402

SHARE_MODES = ro.MODES + ["other"]


def by_seed(dirs, label):
    runs = {}
    for d in dirs:
        out = ro.output_dir(d)
        seed = ro.seed_of(out)
        if seed in runs:
            raise SystemExit(f"{label}: two runs with seed {seed}: {runs[seed]} and {out}")
        runs[seed] = out
    return runs


def per_seed(o0, o1, stops):
    t0, t1 = ro.read_trips(o0), ro.read_trips(o1)
    a0 = t0[ro.in_drt_area(t0, stops)]
    a1 = t1[ro.in_drt_area(t1, stops)]
    s0 = a0["mode"].value_counts(normalize=True).reindex(SHARE_MODES).fillna(0) * 100
    s1 = a1["mode"].value_counts(normalize=True).reindex(SHARE_MODES).fillna(0) * 100
    r = {"area trips S0a": len(a0), "area trips S1": len(a1),
         "area PT trips S0a": int((a0["mode"] == "pt").sum()), "area PT trips S1": int((a1["mode"] == "pt").sum())}
    r["area PT change [trips]"] = r["area PT trips S1"] - r["area PT trips S0a"]
    r["area PT change [pp]"] = s1["pt"] - s0["pt"]
    for m in SHARE_MODES:
        r[f"area share {m} S0a [%]"] = s0[m]
        r[f"area share {m} S1 [%]"] = s1[m]
    for k, v in ro.drt_kpis(o1).items():
        r[f"S1 DRT {k}"] = v
    return r


def summarize(table):
    """table: one column per seed. Adds mean, sd, min, max (sd needs two seeds)."""
    t = table.astype(float)
    return pd.concat([t, pd.DataFrame({"mean": t.mean(axis=1), "sd": t.std(axis=1, ddof=1) if t.shape[1] > 1 else float("nan"),
                                       "min": t.min(axis=1), "max": t.max(axis=1)})], axis=1)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--s0a", nargs="+", required=True, help="S0a run or output folders, one per seed")
    ap.add_argument("--s1", nargs="+", required=True, help="S1 run or output folders, one per seed")
    ap.add_argument("--csv", help="also write the table to this CSV file")
    a = ap.parse_args()
    r0, r1 = by_seed(a.s0a, "S0a"), by_seed(a.s1, "S1")
    if set(r0) != set(r1):
        raise SystemExit(f"seeds differ: S0a {sorted(r0)}, S1 {sorted(r1)}; every seed needs an S0a and an S1 run")
    stops = ro.drt_stops()
    cols = {}
    for seed in sorted(r0):
        print(f"seed {seed}: S0a {r0[seed]} | S1 {r1[seed]}")
        cols[f"seed {seed}"] = pd.Series(per_seed(r0[seed], r1[seed], stops))
    tab = summarize(pd.DataFrame(cols))
    pd.set_option("display.width", 200)
    print(f"\n{len(cols)} seed(s)\n")
    print(tab.round(2).to_string())
    if a.csv:
        tab.to_csv(a.csv)
        print(f"\nwritten to {a.csv}")


if __name__ == "__main__":
    main()
