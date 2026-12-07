#!/usr/bin/env python3
"""Post-run checks of the S1 smoke run (spec step 3d). Reads the output folder only.

usage: check_s1_smoke.py <run dir or output dir> [--events FILE] [--plans FILE]

Checks (exit code 1 if any fails):
  1. DRT rides > 0 in at least one iteration (drt_utilisation.csv)
  2. no agent stuck on a drt or drt_rejected leg (stuckAndAbort events); other stuck persons are only reported
  3. rejections counted: drt_rejections.csv total == number of 'PassengerRequest rejected' events of that iteration
  4. no synthetic line in the mobsim: no TransitDriverStarts event of a route starting with drtsyn_
  5. every trip with a drt leg has routing mode pt on all its legs (output_plans.xml.gz, selected plans)
  6. start-up reroute happened (drt_startup_reroute.csv, trips_rerouted > 0)
and prints utilisation and waits.
"""
import argparse
import csv
import gzip
import re
import sys
from pathlib import Path
import xml.etree.ElementTree as ET


def opener(path):
    return gzip.open(path, "rt", encoding="utf-8") if str(path).endswith(".gz") else open(path, encoding="utf-8")


def find_output(path):
    path = Path(path)
    for candidate in (path, path / "output"):
        if (candidate / "drt_utilisation.csv").exists():
            return candidate
    raise SystemExit(f"no drt_utilisation.csv in {path} or {path / 'output'}")


def last_events(output):
    files = []
    for f in (output / "ITERS").glob("it.*/*.events.xml*"):
        m = re.match(r"(\d+)\.events", f.name)
        if m:
            files.append((int(m.group(1)), f))
    if not files:
        return None, None
    iteration, f = max(files)
    return iteration, f


def read_csv(path):
    with open(path, encoding="utf-8") as f:
        return list(csv.DictReader(f))


def scan_events(path):
    counts = {"stuck": 0, "stuck_drt": 0, "stuck_drivers": 0, "rejected": 0, "synthetic": 0, "rejected_arrivals": 0}
    with opener(path) as f:
        for line in f:
            if 'type="stuckAndAbort"' in line:
                # transit drivers (ids pt_...) still on the road at the end of the day are reported by MATSim: not counted
                m = re.search(r'person="([^"]*)"', line)
                if m and m.group(1).startswith("pt_"):
                    counts["stuck_drivers"] += 1
                else:
                    counts["stuck"] += 1
                    # the leg the person was on; none if it was in an activity
                    leg = re.search(r'legMode="([^"]*)"', line)
                    if leg and leg.group(1) in ("drt", "drt_rejected"):
                        counts["stuck_drt"] += 1
            elif 'type="PassengerRequest rejected"' in line:
                counts["rejected"] += 1
            elif 'type="TransitDriverStarts"' in line and 'transitRouteId="drtsyn_' in line:
                counts["synthetic"] += 1
            elif 'type="arrival"' in line and 'legMode="drt_rejected"' in line:
                counts["rejected_arrivals"] += 1
    return counts


def scan_plans(path):
    """Returns (trips with drt leg, trips where a leg lacks routing mode pt, wrong examples)."""
    with_drt = 0
    wrong = []
    with opener(path) as f:
        for _, person in ET.iterparse(f, events=("end",)):
            if person.tag != "person":
                continue
            for plan in person.findall("plan"):
                if plan.get("selected") != "yes":
                    continue
                trip = []
                for el in plan:
                    if el.tag == "leg":
                        mode = el.get("mode")
                        routing = None
                        for a in el.iter("attribute"):
                            if a.get("name") == "routingMode":
                                routing = a.text
                        trip.append((mode, routing))
                    elif el.tag == "activity" and el.get("type", "").endswith("interaction"):
                        continue
                    elif el.tag == "activity":
                        if any(m == "drt" for m, _ in trip):
                            with_drt += 1
                            if any(r != "pt" for _, r in trip):
                                wrong.append((person.get("id"), trip))
                        trip = []
            person.clear()
    return with_drt, wrong


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("run")
    ap.add_argument("--events")
    ap.add_argument("--plans")
    args = ap.parse_args()

    out = find_output(args.run)
    results = []

    def check(name, ok, detail):
        results.append(ok)
        print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}")

    util = read_csv(out / "drt_utilisation.csv")
    rides = sum(int(r["rides"]) for r in util)
    check("DRT rides > 0", rides > 0, f"{rides} rides in {len(util)} iterations")

    rej = read_csv(out / "drt_rejections.csv") if (out / "drt_rejections.csv").exists() else []
    totals = {int(r["iteration"]): (int(r["requests"]), int(r["rejections"])) for r in rej if r["group"] == "all"}
    check("rejections counted", bool(totals), "per iteration (requests, rejections): " + str(totals))

    iteration, events = (None, None)
    if args.events:
        events = Path(args.events)
        m = re.match(r"(\d+)\.events", events.name)
        iteration = int(m.group(1)) if m else None
    else:
        iteration, events = last_events(out)
    if events is None:
        check("events file", False, "no events file found (writeEventsInterval?)")
    else:
        c = scan_events(events)
        # The spec requires zero agents stuck because of the DRT. Agents still waiting for PT, walking or in an
        # activity at the end of the simulated day also occur in S0 (about 370 to 480 at 10 %) and are only reported.
        check("no agent stuck on a drt leg", c["stuck_drt"] == 0,
              f"{c['stuck_drt']} stuck on a drt or drt_rejected leg in iteration {iteration}; "
              f"{c['stuck']} persons stuck at the end of the day in total "
              f"(plus {c['stuck_drivers']} transit drivers, not counted)")
        counted = totals.get(iteration)
        check("rejection count equals events", counted is not None and counted[1] == c["rejected"],
              f"file {counted[1] if counted else 'n/a'}, events {c['rejected']}, drt_rejected arrivals {c['rejected_arrivals']}")
        check("no synthetic line in the mobsim", c["synthetic"] == 0, f"{c['synthetic']} TransitDriverStarts on drtsyn_ routes")

    plans = Path(args.plans) if args.plans else out / "output_plans.xml.gz"
    if plans.exists():
        with_drt, wrong = scan_plans(plans)
        check("drt trips keep routing mode pt", not wrong and with_drt > 0,
              f"{with_drt} trips with a drt leg, {len(wrong)} with a leg that is not routing mode pt {wrong[:2]}")
    else:
        check("drt trips keep routing mode pt", False, f"{plans} not found")

    reroute = out / "drt_startup_reroute.csv"
    if reroute.exists():
        r = read_csv(reroute)[0]
        check("start-up reroute", int(r["trips_rerouted"]) > 0,
              f"{r['trips_rerouted']} trips rerouted, {r['trips_with_drt']} now with a drt leg ({r['plans_checked']} plans checked)")
    else:
        check("start-up reroute", False, "drt_startup_reroute.csv missing")

    print("\nUtilisation and waits per iteration:")
    cols = ["iteration", "requests", "rejected", "rides", "vehicle_utilisation", "mean_occupancy_when_occupied",
            "idle_share", "requests_per_vehicle", "mean_wait_s"]
    print("  " + "  ".join(f"{c[:12]:>12}" for c in cols))
    for r in util:
        print("  " + "  ".join(f"{r[c]:>12}" for c in cols))

    ok = all(results)
    print("\nALL CHECKS PASSED" if ok else "\nSOME CHECKS FAILED")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
