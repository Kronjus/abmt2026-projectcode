"""Readers shared by cohort_check.py and seed_spread.py. They read MATSim output folders only (no simulation).

A run is given as its run folder or its output folder (results/<run name> or results/<run name>/output): both work.
"""
import gzip
import re
from pathlib import Path

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
DRT_INPUTS = ROOT / "data/Fribourg_10pct/drt_s1_inputs"
AREA_RADIUS_M = 500           # a trip touches the DRT area if it starts or ends this close to a DRT stop (as the notebook)
MODES = ["car", "car_passenger", "pt", "walk", "bike"]
DRT_LEG_MODES = ("drt", "drt_rejected")


def output_dir(path):
    path = Path(path)
    for candidate in (path, path / "output"):
        if (candidate / "output_trips.csv.gz").exists():
            return candidate
    raise SystemExit(f"no output_trips.csv.gz in {path} or {path / 'output'}")


def seed_of(out):
    """global.randomSeed of a run: meta/run.txt (seed=<n>), else output_config.xml."""
    run_txt = out / "meta/run.txt"
    if run_txt.exists():
        m = re.search(r"\bseed=(\d+)", run_txt.read_text())
        if m:
            return int(m.group(1))
    m = re.search(r'name="randomSeed" value="(\d+)"', (out / "output_config.xml").read_text(encoding="utf-8"))
    return int(m.group(1)) if m else None


def read_trips(out):
    t = pd.read_csv(out / "output_trips.csv.gz", sep=";", dtype={"person": str, "trip_id": str}, low_memory=False,
                    usecols=["person", "trip_id", "main_mode", "modes", "start_x", "start_y", "end_x", "end_y",
                             "first_pt_boarding_stop", "last_pt_egress_stop"])
    t["mode"] = t.main_mode.replace({"remote_walk": "walk"})
    t.loc[~t["mode"].isin(MODES), "mode"] = "other"
    t["has_drt"] = t.modes.fillna("").str.split("-").map(lambda m: any(x in DRT_LEG_MODES for x in m))
    return t


def read_pt_legs(out):
    """The scheduled PT legs (transit_line set) of every trip: line sequence, first access and last egress stop."""
    legs = pd.read_csv(out / "output_legs.csv.gz", sep=";", low_memory=False, dtype=str,
                       usecols=["trip_id", "mode", "access_stop_id", "egress_stop_id", "transit_line"])
    legs = legs[legs.transit_line.notna()]
    g = legs.groupby("trip_id", sort=False)
    return pd.DataFrame({"lines": g.transit_line.agg(tuple), "access": g.access_stop_id.first(),
                         "egress": g.egress_stop_id.last()})


def drt_stops():
    s = pd.read_csv(DRT_INPUTS / "drt_stops/drt_stops.csv")
    return s[["x", "y"]].to_numpy(float)


def removed_lines():
    return set(pd.read_csv(DRT_INPUTS / "removed_lines.csv", dtype=str).lineId)


def near(x, y, points, radius=AREA_RADIUS_M, chunk=200_000):
    """True where (x, y) is within radius of any of the points (exact, chunked)."""
    xy = np.column_stack([np.asarray(x, float), np.asarray(y, float)])
    out = np.zeros(len(xy), bool)
    r2 = radius * radius
    for i in range(0, len(xy), chunk):
        d = xy[i:i + chunk, None, :] - points[None, :, :]
        out[i:i + chunk] = ((d ** 2).sum(-1) <= r2).any(1)
    return out


def in_drt_area(trips, stops=None):
    stops = drt_stops() if stops is None else stops
    return near(trips.start_x, trips.start_y, stops) | near(trips.end_x, trips.end_y, stops)


def stuck_persons(out):
    """Persons (not transit drivers pt_*) with a stuckAndAbort event in the final events file, and how many of them
    were on a drt / drt_rejected leg. As check_s1_smoke.py, which counts the same events."""
    events = out / "output_events.xml.gz"
    persons, on_drt, drivers = set(), set(), 0
    with gzip.open(events, "rt", encoding="utf-8") as f:
        for line in f:
            if 'type="stuckAndAbort"' not in line:
                continue
            p = re.search(r'person="([^"]*)"', line).group(1)
            if p.startswith("pt_"):
                drivers += 1
                continue
            persons.add(p)
            leg = re.search(r'legMode="([^"]*)"', line)
            if leg and leg.group(1) in DRT_LEG_MODES:
                on_drt.add(p)
    return {"stuck persons": len(persons), "on a drt leg": len(on_drt), "transit drivers (not counted)": drivers}


def drt_kpis(out):
    """DRT KPIs of the final iteration of an S1 run: requests, rejection rate, mean and p75 wait."""
    legs = pd.read_csv(out / "output_drt_legs_drt.csv", sep=";")
    rej = pd.read_csv(out / "output_drt_rejections_drt.csv", sep=";")
    requests = len(legs) + len(rej)
    return {"requests": requests, "rides": len(legs), "rejections": len(rej),
            "rejection rate [%]": 100 * len(rej) / requests if requests else np.nan,
            "mean wait [min]": legs.waitTime.mean() / 60, "p75 wait [min]": legs.waitTime.quantile(.75) / 60}
