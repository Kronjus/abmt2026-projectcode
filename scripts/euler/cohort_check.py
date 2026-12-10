#!/usr/bin/env python3
"""Cohort check: where did the PT trips of S0a go in S1? Reads two existing output folders (no simulation).

usage: cohort_check.py --s0a results/s0a_60it --s1 results/s1_60it [--no-stuck] [--csv FILE]

Trips are matched by trip_id. The PT trips of S0a (routing mode pt) are split into
  (a) DRT area, used line 533 or 540     (a leg on a line of drt_s1_inputs/removed_lines.csv)
  (b) DRT area, did not use 533/540
  (c) rest of the canton                 (the background: the DRT cannot reach these trips)
DRT area: the trip starts or ends within 500 m of a DRT stop (S0a coordinates), as in analyse_s1.ipynb.

For each cohort: trips, share that left PT and where to, share still PT with a drt leg, and, for the trips still PT,
how many changed their PT line sequence or their first access / last egress stop. The rate of these changes in (c)
is the background (route choice noise between two runs); (b) above it points to a DRT effect on PT routes.
Also: the gross PT flows in the DRT area (leavers and joiners), and the persons stuck at the end of the day in both
runs (final events file; --no-stuck skips this slow part).
"""
import argparse
import sys
from pathlib import Path

import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_outputs as ro  # noqa: E402

DEST = ["car", "car_passenger", "walk", "bike", "other"]


def cohort_table(j):
    rows = {}
    for name, c in j.groupby("cohort", sort=False):
        n = len(c)
        stay = c[c.mode_s1 == "pt"]
        left = c[c.mode_s1 != "pt"]
        same_lines = stay.lines_s0a.notna() & stay.lines_s1.notna() & (stay.lines_s0a == stay.lines_s1)
        same_stops = (stay.access_s0a == stay.access_s1) & (stay.egress_s0a == stay.egress_s1)
        r = {"trips": n, "left PT": len(left), "left PT [%]": 100 * len(left) / n}
        for d in DEST:
            r[f"-> {d}"] = int((left.mode_s1 == d).sum())
        r.update({
            "PT with drt leg": int(stay.has_drt.sum()), "PT with drt leg [%]": 100 * stay.has_drt.sum() / n,
            "PT, no drt": int((~stay.has_drt).sum()),
            "  of which line sequence changed": int((~stay.has_drt & ~same_lines).sum()),
            "  of which access/egress stop changed": int((~stay.has_drt & ~same_stops).sum()),
            "  of which unchanged (lines and stops)": int((~stay.has_drt & same_lines & same_stops).sum()),
        })
        r["changed lines or stops [% of PT, no drt]"] = 100 * (1 - r["  of which unchanged (lines and stops)"]
                                                              / max(r["PT, no drt"], 1))
        rows[name] = r
    return pd.DataFrame(rows)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--s0a", required=True, help="S0a run or output folder")
    ap.add_argument("--s1", required=True, help="S1 run or output folder (same seed)")
    ap.add_argument("--no-stuck", action="store_true", help="skip counting stuck persons in the events")
    ap.add_argument("--csv", help="also write the cohort table to this CSV file")
    a = ap.parse_args()
    o0, o1 = ro.output_dir(a.s0a), ro.output_dir(a.s1)
    s0, s1 = ro.seed_of(o0), ro.seed_of(o1)
    print(f"S0a: {o0}  (seed {s0})\nS1:  {o1}  (seed {s1})")
    if s0 != s1:
        print(f"WARNING: different seeds ({s0} vs {s1}): the comparison mixes seed noise into the cohorts")

    t0, t1 = ro.read_trips(o0), ro.read_trips(o1)
    t0["area"] = ro.in_drt_area(t0)
    p0, p1 = ro.read_pt_legs(o0), ro.read_pt_legs(o1)
    lines = ro.removed_lines()
    t0["used_533_540"] = t0.trip_id.map(p0.lines).map(lambda ls: isinstance(ls, tuple) and bool(lines & set(ls)))

    j = t0.merge(t1[["trip_id", "mode", "has_drt"]], on="trip_id", how="left", suffixes=("_s0a", "_s1"))
    unmatched = j.mode_s1.isna().sum()
    j = j[j.mode_s1.notna()].rename(columns={"has_drt_s1": "has_drt"})
    j["has_drt"] = j.has_drt.astype(bool)   # object after the left merge: ~ would not negate
    for tag, p in (("s0a", p0), ("s1", p1)):
        j[f"lines_{tag}"] = j.trip_id.map(p.lines)
        j[f"access_{tag}"] = j.trip_id.map(p.access)
        j[f"egress_{tag}"] = j.trip_id.map(p.egress)
    print(f"trips: S0a {len(t0)}, S1 {len(t1)}, matched {len(j)}, S0a trips without a match in S1: {unmatched}")

    pt = j[j.mode_s0a == "pt"].copy()
    pt["cohort"] = "(c) rest of canton"
    pt.loc[pt.area & ~pt.used_533_540, "cohort"] = "(b) DRT area, no 533/540"
    pt.loc[pt.area & pt.used_533_540, "cohort"] = "(a) DRT area, used 533/540"
    pt.loc[~pt.area & pt.used_533_540, "cohort"] = "(a') outside area, used 533/540"
    order = ["(a) DRT area, used 533/540", "(b) DRT area, no 533/540", "(a') outside area, used 533/540",
             "(c) rest of canton"]
    pt["cohort"] = pd.Categorical(pt.cohort, order)
    tab = cohort_table(pt.sort_values("cohort"))
    tab = tab[[c for c in order if c in tab.columns]]

    pd.set_option("display.width", 200)
    print("\nPT trips of S0a, by cohort: what they are in S1")
    fmt = tab.copy().astype(object)
    for idx in tab.index:
        fmt.loc[idx] = [f"{v:.1f}" if "[%" in idx else f"{int(v)}" for v in tab.loc[idx]]
    print(fmt.to_string())

    # gross PT flows in the DRT area: net change = joiners - leavers
    area = j[j.area]
    leavers = ((area.mode_s0a == "pt") & (area.mode_s1 != "pt")).sum()
    joiners = ((area.mode_s0a != "pt") & (area.mode_s1 == "pt")).sum()
    rest = j[~j.area]
    r_leave = ((rest.mode_s0a == "pt") & (rest.mode_s1 != "pt")).sum() / max((rest.mode_s0a == "pt").sum(), 1)
    r_join = ((rest.mode_s0a != "pt") & (rest.mode_s1 == "pt")).sum() / max((rest.mode_s0a != "pt").sum(), 1)
    n_pt0, n_npt0 = (area.mode_s0a == "pt").sum(), (area.mode_s0a != "pt").sum()
    print(f"\nDRT area ({len(area)} matched trips): PT S0a {n_pt0} -> S1 {(area.mode_s1 == 'pt').sum()}; "
          f"leavers {leavers}, joiners {joiners}, net {joiners - leavers:+d}")
    print(f"  expected at the rest-of-canton rates (leave {100*r_leave:.2f} %, join {100*r_join:.2f} %): "
          f"leavers {r_leave*n_pt0:.1f}, joiners {r_join*n_npt0:.1f}, net {r_join*n_npt0 - r_leave*n_pt0:+.1f}")
    jn = area[(area.mode_s0a != "pt") & (area.mode_s1 == "pt")]
    print(f"  joiners from: {jn.mode_s0a.value_counts().to_dict()}, with a drt leg: {int(jn.has_drt.sum())}")

    if a.csv:
        tab.to_csv(a.csv)
        print(f"\ncohort table written to {a.csv}")

    if not a.no_stuck:
        print("\nPersons stuck at the end of the day (stuckAndAbort, final iteration, transit drivers excluded):")
        st = pd.DataFrame({"S0a": ro.stuck_persons(o0), "S1": ro.stuck_persons(o1)})
        print(st.to_string())


if __name__ == "__main__":
    main()
