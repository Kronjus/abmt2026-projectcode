#!/usr/bin/env python
"""
Identify underused bus lines in an eqasim / MATSim simulation output and decide which
of them are good candidates to be replaced by an autonomous mobility-on-demand (AMOD)
service. Produces candidate tables, AMOD service areas and a map.

Inputs (all read from the simulation output directory unless noted):
  pt_passenger_counts.csv.gz   boardings / alightings per stop, route, vehicle, 15 min bin
  pt_link_volumes.csv.gz       passengers per link, route, 15 min bin
  output_legs.csv.gz           every PT leg with line, route, access / egress stop and time
  output_transitSchedule.xml.gz, output_transitVehicles.xml.gz, output_network.xml.gz
  <scenario-dir>/fribourg_network_geometry.csv   link geometries (map only)
  <scenario-dir>/Boundary/*.shp                  scenario boundary

Method, in three layers. All counts are scaled from the simulated sample to the full
population (1 / sampleSize).

 1. IS THE LINE UNDERUSED?  (indicators per bus line, both directions pooled)
      occupancy         passenger-km / offered capacity-km        (low = underused)
      productivity      boardings per vehicle-hour                (low = underused)
      peak load factor  90th percentile over trips of the max load / capacity
                                                                  (low = underused)
      low-load trips    share of trips that never exceed LOW_LOAD_FACTOR of capacity
                                                                  (high = underused)
    Each indicator becomes a percentile rank among the assessable lines; the underuse
    index is their weighted mean. A line counts as underused only if it is (a) in the
    top quartile of the index, (b) objectively empty (occupancy < OCC_MAX and p90 peak
    load factor < PEAK_MAX, so a healthy network does not get a bottom quartile
    anyway) and (c) stays in the top quartile in at least MIN_STABILITY of N random
    re-weightings (the result does not hinge on the chosen weights).

 2. CAN AN AMOD FLEET SERVE ITS DEMAND?  (from the PT legs: real origin-destination pairs)
    Each bus passenger is replaced by an AMOD trip of beeline length x AMOD_DETOUR,
    plus AMOD_DEADHEAD empty km per occupied km, shared by AMOD_OCCUPANCY passengers.
      amod_fleet        vehicles needed in the busiest hour (at AMOD_UTILIZATION)
      amod_vkm_ratio    AMOD vehicle-km / bus vehicle-km (also at no pooling: _low)
      amod_cost_ratio   amod_vkm_ratio x AMOD_REL_COST, the cost of AMOD relative to the bus
      breakeven_rel_cost  1 / amod_vkm_ratio: AMOD wins if its cost per vehicle-km is below
                        this share of the bus cost per vehicle-km
      median_trip_km    median beeline trip length (long trips belong on a bus or rail)
    A line is AMOD-suitable if the fleet is <= AMOD_FLEET_MAX, the cost ratio is <= 1 and
    the median trip is short. AMOD_REL_COST (AMOD cost per vehicle-km relative to the bus,
    driver included in the bus cost) is an ASSUMPTION that largely decides the result:
    a bus runs its route regardless of load, so an AMOD fleet usually drives several times
    the bus vehicle-km and only wins if a driverless vehicle-km is much cheaper. Set it
    from your own cost model and read amod_cost_sensitivity.csv for how the candidate set
    reacts to it.
    Sole-provider and feeder roles are NOT vetoes: AMOD keeps the access that a
    discontinued line would take away, and a stop-based AMOD feeder is the natural
    substitute for a low-demand rail feeder. They only select the suggested scheme.

 3. CAN THE RESULT BE TRUSTED?
      boundary exposure   stops outside the extent or termini near its edge: demand is
                          truncated by the scenario cut
      trimmed routes      routes that start with a non-zero stop offset were trimmed by
                          the scenario cutter. Before the 2026-11 cutter fix such routes
                          were served too early, so boarding agents could miss the vehicle
                          and ridership is understated.
    Underused lines with either flag are put on a watch list (WATCH_UNRELIABLE) instead
    of being recommended.

Categories: AMOD_CANDIDATE, UNDERUSED_KEEP_BUS (underused, but too much or too long
demand for AMOD), WATCH_UNRELIABLE, BORDERLINE, ADEQUATE, LIMITED_SERVICE.

Caveats: the simulation is a 10 % sample, so one sampled passenger is worth ten and
trip-level indicators are noisy (hence per-line aggregation and the stability test).
The AMOD numbers are first-order sizing estimates, not a fleet simulation: they ignore
spatial pooling limits, repositioning policy and congestion. Use them to rank and screen,
then confirm the shortlist with a DRT run.

Usage:
  python scripts/underused_bus_lines.py \
      --output-dir data/Fribourg_10pct/output_basecase_60it
"""
import argparse
import gzip
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

import numpy as np
import pandas as pd

# ----------------------------------------------------------------------------------
# Defaults (all overridable on the command line)
# ----------------------------------------------------------------------------------
DEFAULTS = dict(
    min_departures=4,  # lines with fewer departures per day are not assessed
    occ_max=0.25,  # absolute guard: occupancy below this ...
    peak_max=0.50,  # ... and p90 peak load factor below this
    quantile=0.75,  # relative layer: top quartile of the underuse index
    min_stability=0.60,  # share of random weightings in which the line stays in the top quartile
    low_load_factor=0.25,  # a trip is "low-load" if its max load stays below this share of capacity
    walk_radius=300.0,  # m, stops closer than this count as the same catchment
    min_alt_departures=16,  # an alternative line needs at least this many departures per day
    sole_share_max=0.50,  # more than this share of passenger activity at sole-provider stops -> protected
    feeder_share_max=0.50,  # more than this share of passenger activity near rail -> protected
    boundary_buffer=1000.0,  # m, termini closer than this to the boundary count as exposed
    match_gap=1800.0,  # s, max distance between a count bin and the scheduled stop time
    amod_occupancy=1.5,  # central assumption: passengers sharing an AMOD vehicle
    amod_occupancy_low=1.0,  # conservative assumption: no pooling
    amod_detour=1.3,  # network distance / beeline distance
    amod_deadhead=0.4,  # empty vehicle-km per occupied vehicle-km
    amod_speed_kmh=30.0,  # average speed incl. pick-up and drop-off
    amod_utilization=0.7,  # share of an hour a vehicle can be busy at peak
    amod_fleet_max=20,  # max vehicles one line's AMOD substitute may need at peak
    amod_rel_cost=0.25,  # ASSUMPTION: AMOD cost per vehicle-km / bus cost per vehicle-km (driver included)
    amod_trip_km_max=15.0,  # median beeline trip length must not exceed this
    trimmed_share_max=0.5,  # share of departures on trimmed routes above which results are unreliable
    service_area_buffer=500.0,  # m around the stops for the AMOD service area
    n_draws=1000,
    seed=42,
)

WEIGHTS = {  # default weights of the underuse index
    "occupancy": 0.30,
    "productivity": 0.30,
    "peak_load_factor": 0.25,
    "low_load_trip_share": 0.15,
}

CATEGORIES = {  # label -> (colour, description)
    "AMOD_CANDIDATE": ("#d7191c", "Underused and a small, short-trip demand an AMOD fleet can serve"),
    "UNDERUSED_KEEP_BUS": ("#fdae61", "Underused, but too much or too long demand for AMOD"),
    "WATCH_UNRELIABLE": ("#7b3294", "Underused, but demand biased by the scenario cut"),
    "BORDERLINE": ("#ffd92f", "Relatively weak, but fails the absolute or stability test"),
    "ADEQUATE": ("#2c7bb6", "Adequately used"),
    "LIMITED_SERVICE": ("#999999", "Too few departures to assess"),
}
DRAW_ORDER = ["LIMITED_SERVICE", "ADEQUATE", "BORDERLINE", "WATCH_UNRELIABLE", "UNDERUSED_KEEP_BUS", "AMOD_CANDIDATE"]


# ----------------------------------------------------------------------------------
# Helpers
# ----------------------------------------------------------------------------------
def local(tag):
    return tag.rsplit("}", 1)[-1]


def hms(value):
    """'HH:MM[:SS]' (may exceed 24 h) -> seconds, None if missing."""
    if value is None:
        return None
    parts = [int(float(p)) for p in value.split(":")]
    while len(parts) < 3:
        parts.append(0)
    return parts[0] * 3600 + parts[1] * 60 + parts[2]


def open_text(path):
    path = Path(path)
    return gzip.open(path, "rt", encoding="utf-8") if path.suffix == ".gz" else open(path, encoding="utf-8")


def log(msg):
    print(msg, flush=True)


# ----------------------------------------------------------------------------------
# Loading
# ----------------------------------------------------------------------------------
def read_sample_size(output_dir):
    cfg = Path(output_dir) / "output_config.xml"
    if cfg.exists():
        match = re.search(r'name="sampleSize"\s+value="([0-9.]+)"', cfg.read_text(encoding="utf-8"))
        if match:
            return float(match.group(1))
    return None


def load_schedule(path):
    root = ET.parse(gzip.open(path)).getroot()
    stops = {}
    for el in root.iter():
        if local(el.tag) == "stopFacility":
            stops[el.get("id")] = dict(
                x=float(el.get("x")), y=float(el.get("y")), name=el.get("name") or el.get("id"),
                link=el.get("linkRefId"))

    routes = []
    for line in root.iter():
        if local(line.tag) != "transitLine":
            continue
        for route in line:
            if local(route.tag) != "transitRoute":
                continue
            r = dict(route_id=route.get("id"), line_id=line.get("id"), line_name=line.get("name") or line.get("id"),
                     mode=None, stops=[], links=[], deps=[])
            for child in route:
                tag = local(child.tag)
                if tag == "transportMode":
                    r["mode"] = child.text
                elif tag == "routeProfile":
                    for s in child:
                        arr, dep = hms(s.get("arrivalOffset")), hms(s.get("departureOffset"))
                        r["stops"].append((s.get("refId"), arr, dep if dep is not None else arr))
                elif tag == "route":
                    r["links"] = [l.get("refId") for l in child]
                elif tag == "departures":
                    for d in child:
                        r["deps"].append((d.get("id"), hms(d.get("departureTime")), d.get("vehicleRefId")))
            routes.append(r)
    return stops, routes


def load_vehicle_capacity(path):
    root = ET.parse(gzip.open(path)).getroot()
    type_cap, veh_type = {}, {}
    for el in root:
        tag = local(el.tag)
        if tag == "vehicleType":
            for c in el:
                if local(c.tag) == "capacity":
                    type_cap[el.get("id")] = int(c.get("seats", 0)) + int(c.get("standingRoomInPersons", 0))
        elif tag == "vehicle":
            veh_type[el.get("id")] = el.get("type")
    return {v: type_cap.get(t, np.nan) for v, t in veh_type.items()}


def load_network(path):
    """Link lengths and endpoint coordinates (needed for geometry fallback)."""
    nodes, links = {}, {}
    with gzip.open(path) as fh:
        for _, el in ET.iterparse(fh, events=("end",)):
            tag = local(el.tag)
            if tag == "node":
                nodes[el.get("id")] = (float(el.get("x")), float(el.get("y")))
            elif tag == "link":
                links[el.get("id")] = (el.get("from"), el.get("to"), float(el.get("length")))
            if tag in ("node", "link"):
                el.clear()
    return nodes, links


# ----------------------------------------------------------------------------------
# Trip reconstruction
# ----------------------------------------------------------------------------------
def reconstruct_trips(pc, bus_routes, vehicle_cap, bin_seconds, match_gap):
    """
    Assign every passenger count row (vehicle, route, stop, time bin) to a scheduled
    departure of that vehicle on that route and rebuild per-trip loads.
    Returns a DataFrame with one row per scheduled departure (also empty ones).
    """
    dep_index = defaultdict(list)  # (route, vehicle) -> [(dep_id, dep_time)]
    stop_pos = {}  # route -> stop_id -> [(index, offset)]
    for r in bus_routes:
        pos = defaultdict(list)
        for k, (stop_id, _, off) in enumerate(r["stops"]):
            pos[stop_id].append((k, off if off is not None else 0))
        stop_pos[r["route_id"]] = pos
        for dep_id, t, veh in r["deps"]:
            dep_index[(r["route_id"], veh)].append((dep_id, t))

    board = defaultdict(lambda: defaultdict(int))  # (route, dep) -> stop index -> boardings
    alight = defaultdict(lambda: defaultdict(int))
    unmatched = 0
    total = 0

    for row in pc.itertuples(index=False):
        total += 1
        cands = dep_index.get((row.route_id, row.vehicle_id))
        positions = stop_pos.get(row.route_id, {}).get(row.stop_id)
        if not cands or not positions:
            unmatched += 1
            continue
        b0 = hms(row.time_bin)
        b1 = b0 + bin_seconds
        best = None
        for dep_id, dep_time in cands:
            for k, off in positions:
                ts = dep_time + off
                gap = 0 if b0 <= ts < b1 else min(abs(ts - b0), abs(ts - b1))
                if best is None or gap < best[0]:
                    best = (gap, dep_id, k)
        if best[0] > match_gap:
            unmatched += 1
            continue
        key = (row.route_id, best[1])
        board[key][best[2]] += row.boardings
        alight[key][best[2]] += row.alightings

    records, negative = [], 0
    for r in bus_routes:
        for dep_id, t, veh in r["deps"]:
            key = (r["route_id"], dep_id)
            b, a = board.get(key, {}), alight.get(key, {})
            load, max_load = 0, 0
            for k in sorted(set(b) | set(a)):
                load += b.get(k, 0) - a.get(k, 0)
                if load < 0:  # inconsistent assignment (e.g. delayed vehicle) -> clip
                    negative += 1
                    load = 0
                max_load = max(max_load, load)
            records.append(dict(
                route_id=r["route_id"], line_id=r["line_id"], dep_id=dep_id, dep_time=t,
                capacity=vehicle_cap.get(veh, np.nan),
                boardings=sum(b.values()), max_load=max_load))

    log(f"  count rows: {total}, unmatched to a departure: {unmatched} ({unmatched / max(total, 1):.1%}); "
        f"trips with clipped negative load: {negative}")
    return pd.DataFrame(records)


# ----------------------------------------------------------------------------------
# Metrics
# ----------------------------------------------------------------------------------
def route_table(bus_routes, net_links, vehicle_cap):
    rows = []
    for r in bus_routes:
        length_km = sum(net_links[l][2] for l in r["links"] if l in net_links) / 1000.0
        offsets = [o for _, _, o in r["stops"] if o is not None]
        run_h = (max(offsets) - min(offsets)) / 3600.0 if offsets else 0.0
        caps = [vehicle_cap.get(v, np.nan) for _, _, v in r["deps"]]
        synthetic_km = sum(net_links[l][2] for l in r["links"] if l in net_links and l.startswith("pt_")) / 1000.0
        trimmed = bool(r["stops"]) and (r["stops"][0][2] or 0) > 0
        rows.append(dict(
            route_id=r["route_id"], line_id=r["line_id"], n_departures=len(r["deps"]),
            length_km=length_km, synthetic_km=synthetic_km, run_hours=run_h,
            trimmed_departures=len(r["deps"]) if trimmed else 0,
            vehicle_km=len(r["deps"]) * length_km, vehicle_hours=len(r["deps"]) * run_h,
            capacity_km=float(np.nansum(caps)) * length_km,
            missing_links=sum(1 for l in r["links"] if l not in net_links)))
    return pd.DataFrame(rows)


def percentile_badness(values, higher_is_worse):
    """Percentile rank in [0, 1] where 1 = worst."""
    rank = values.rank(pct=True, method="average")
    return rank if higher_is_worse else 1.0 - rank + 1.0 / len(values)


def line_metrics(routes_df, trips, lv, pc, line_names, line_dirs, sample_size, p):
    scale = 1.0 / sample_size

    # pass-km per route from link volumes
    pass_km = lv.groupby("routeId")["pass_km"].sum() * scale
    routes_df = routes_df.assign(pass_km=routes_df.route_id.map(pass_km).fillna(0.0))

    boardings = pc.groupby("route_id")["boardings"].sum() * scale
    routes_df = routes_df.assign(boardings=routes_df.route_id.map(boardings).fillna(0.0))

    agg = routes_df.groupby("line_id").agg(
        n_routes=("route_id", "count"), n_departures=("n_departures", "sum"), length_km=("length_km", "mean"),
        synthetic_km=("synthetic_km", "mean"), trimmed_departures=("trimmed_departures", "sum"),
        vehicle_km=("vehicle_km", "sum"), vehicle_hours=("vehicle_hours", "sum"),
        capacity_km=("capacity_km", "sum"), pass_km=("pass_km", "sum"), boardings=("boardings", "sum"),
        missing_links=("missing_links", "sum"))
    agg["occupancy"] = agg.pass_km / agg.capacity_km.replace(0, np.nan)
    agg["productivity"] = agg.boardings / agg.vehicle_hours.replace(0, np.nan)
    agg["boardings_per_departure"] = agg.boardings / agg.n_departures
    agg["synthetic_km_share"] = agg.synthetic_km / agg.length_km.replace(0, np.nan)
    agg["trimmed_departure_share"] = agg.trimmed_departures / agg.n_departures

    trips = trips.assign(
        load_factor=trips.max_load * scale / trips.capacity,
        low_load=lambda d: (d.max_load * scale / d.capacity) < p["low_load_factor"])
    tg = trips.groupby("line_id")
    agg["peak_load_factor"] = tg["load_factor"].quantile(0.9)
    agg["low_load_trip_share"] = tg["low_load"].mean()

    agg["line_name"] = [line_names.get(l, l) for l in agg.index]
    agg["directions"] = [" | ".join(line_dirs.get(l, [])) for l in agg.index]
    agg["sampled_boardings"] = (agg.boardings * sample_size).round().astype(int)
    return agg, routes_df


def underuse_index(agg, eligible, p, weights):
    """Relative layer: weighted percentile-rank index + weight-robustness."""
    e = agg.loc[eligible]
    bad = pd.DataFrame({
        "occupancy": percentile_badness(e.occupancy.fillna(0), higher_is_worse=False),
        "productivity": percentile_badness(e.productivity.fillna(0), higher_is_worse=False),
        "peak_load_factor": percentile_badness(e.peak_load_factor.fillna(0), higher_is_worse=False),
        "low_load_trip_share": percentile_badness(e.low_load_trip_share.fillna(1), higher_is_worse=True),
    })
    w = np.array([weights[c] for c in bad.columns])
    index = bad.values @ (w / w.sum())

    rng = np.random.default_rng(p["seed"])
    draws = rng.dirichlet(w / w.sum() * 20, size=p["n_draws"])  # (n_draws, 4)
    idx_draws = bad.values @ draws.T  # (n_lines, n_draws)
    thresholds = np.quantile(idx_draws, p["quantile"], axis=0)
    stability = (idx_draws >= thresholds).mean(axis=1)

    out = pd.DataFrame({"underuse_index": index, "stability": stability}, index=e.index)
    for c in bad.columns:
        out["badness_" + c] = bad[c]
    return out


# ----------------------------------------------------------------------------------
# Context (redundancy, feeder role, boundary)
# ----------------------------------------------------------------------------------
def context_metrics(routes, stops, line_dep_totals, pc_bus, bus_line_ids, boundary_geom, p):
    import shapely
    from shapely.geometry import Point

    stop_ids = list(stops)
    xy = np.array([[stops[s]["x"], stops[s]["y"]] for s in stop_ids])
    idx = {s: i for i, s in enumerate(stop_ids)}

    # which lines serve which stop, and which stops serve rail
    stop_lines = defaultdict(set)
    rail_stops = set()
    line_stops = defaultdict(set)
    for r in routes:
        for stop_id, _, _ in r["stops"]:
            stop_lines[stop_id].add(r["line_id"])
            if r["line_id"] in bus_line_ids:
                line_stops[r["line_id"]].add(stop_id)
            if r["mode"] == "rail":
                rail_stops.add(stop_id)

    rail_idx = np.array([idx[s] for s in rail_stops]) if rail_stops else np.array([], dtype=int)
    near_rail = {}
    for s in stop_ids:
        if len(rail_idx):
            d = np.hypot(xy[rail_idx, 0] - xy[idx[s], 0], xy[rail_idx, 1] - xy[idx[s], 1])
            near_rail[s] = bool((d <= p["walk_radius"]).any())
        else:
            near_rail[s] = False

    strong = {l for l, n in line_dep_totals.items() if n >= p["min_alt_departures"]}

    # per-stop activity of each bus line (sampled passengers, board + alight)
    activity = pc_bus.assign(act=pc_bus.boardings + pc_bus.alightings).groupby(["line_id", "stop_id"])["act"].sum()

    rows = {}
    for line_id in bus_line_ids:
        lstops = [s for s in line_stops[line_id] if s in idx]
        if not lstops:
            continue
        sole = 0
        sole_stops = set()
        for s in lstops:
            d = np.hypot(xy[:, 0] - xy[idx[s], 0], xy[:, 1] - xy[idx[s], 1])
            near = np.nonzero(d <= p["walk_radius"])[0]
            alt = set()
            for j in near:
                alt |= stop_lines[stop_ids[j]]
            alt = (alt - {line_id}) & strong
            if not alt:
                sole += 1
                sole_stops.add(s)

        act = activity.get(line_id, pd.Series(dtype=float))
        total_act = act.sum()
        sole_act = act[[s in sole_stops for s in act.index]].sum() / total_act if total_act > 0 else 0.0
        feeder = act[[near_rail.get(s, False) for s in act.index]].sum() / total_act if total_act > 0 else 0.0

        pts = [Point(stops[s]["x"], stops[s]["y"]) for s in lstops]
        outside = sum(1 for pt in pts if not boundary_geom.contains(pt))
        edge = boundary_geom.boundary
        # termini of the line's routes
        termini = set()
        for r in routes:
            if r["line_id"] == line_id and r["stops"]:
                termini.add(r["stops"][0][0])
                termini.add(r["stops"][-1][0])
        term_dist = [edge.distance(Point(stops[s]["x"], stops[s]["y"])) for s in termini if s in stops]
        near_edge = min(term_dist) if term_dist else np.inf
        rows[line_id] = dict(
            n_stops=len(lstops), sole_provider_stops=sole, sole_provider_share=sole / len(lstops),
            sole_activity_share=float(sole_act), redundancy=1 - sole / len(lstops),
            feeder_share=float(feeder),
            stops_outside_extent=outside, min_terminus_dist_to_boundary_m=float(near_edge))
    return pd.DataFrame.from_dict(rows, orient="index")


# ----------------------------------------------------------------------------------
# AMOD substitution
# ----------------------------------------------------------------------------------
def load_bus_legs(path, route_line, stops):
    """PT legs on bus routes with beeline distance between access and egress stop."""
    legs = pd.read_csv(path, sep=";", usecols=["dep_time", "access_stop_id", "egress_stop_id", "transit_route"],
                       dtype=str)
    legs = legs[legs.transit_route.isin(route_line)].copy()
    ok = legs.access_stop_id.isin(stops) & legs.egress_stop_id.isin(stops)
    log(f"  {len(legs)} bus legs, {int((~ok).sum())} dropped (stop not in schedule)")
    legs = legs[ok].copy()
    ax = legs.access_stop_id.map(lambda s: stops[s]["x"])
    ay = legs.access_stop_id.map(lambda s: stops[s]["y"])
    ex = legs.egress_stop_id.map(lambda s: stops[s]["x"])
    ey = legs.egress_stop_id.map(lambda s: stops[s]["y"])
    legs["direct_km"] = np.hypot(ax - ex, ay - ey) / 1000.0
    legs["hour"] = (pd.to_timedelta(legs.dep_time).dt.total_seconds() // 3600).astype(int)
    legs["direction"] = legs.transit_route.str.rsplit(".", n=1).str[-1]  # GTFS H / R
    legs["line_id"] = legs.transit_route.map(route_line)
    return legs


def amod_metrics(legs, agg, sample_size, p):
    """First-order sizing of an AMOD fleet that would carry the line's passengers."""
    scale = 1.0 / sample_size
    legs = legs.assign(veh_km=legs.direct_km * p["amod_detour"] * (1 + p["amod_deadhead"]))
    legs["veh_h"] = legs.veh_km / p["amod_speed_kmh"]

    g = legs.groupby("line_id")
    out = pd.DataFrame(index=agg.index)
    out["amod_demand_day"] = g.size().reindex(out.index).fillna(0) * scale
    out["median_trip_km"] = g.direct_km.median().reindex(out.index)
    out["p90_trip_km"] = g.direct_km.quantile(0.9).reindex(out.index)
    peak = legs.groupby(["line_id", "direction", "hour"]).size() * scale
    out["peak_pax_h_dir"] = peak.groupby("line_id").max().reindex(out.index).fillna(0)

    km_total = g.veh_km.sum().reindex(out.index).fillna(0) * scale
    busy_h = legs.groupby(["line_id", "hour"]).veh_h.sum().groupby("line_id").max().reindex(out.index).fillna(0) * scale
    bus_km = agg.vehicle_km.replace(0, np.nan)
    for tag, occ in (("", p["amod_occupancy"]), ("_low", p["amod_occupancy_low"])):
        out["amod_vkm" + tag] = km_total / occ
        out["amod_vkm_ratio" + tag] = out["amod_vkm" + tag] / bus_km
        out["amod_fleet" + tag] = np.ceil(busy_h / occ / p["amod_utilization"])
    return out


def service_areas(line_stops, stops, line_ids, buffer_m, crs):
    import geopandas as gpd
    from shapely.geometry import Point
    from shapely.ops import unary_union

    rows = []
    for line_id in line_ids:
        pts = [Point(stops[s]["x"], stops[s]["y"]).buffer(buffer_m) for s in line_stops.get(line_id, []) if s in stops]
        if pts:
            geom = unary_union(pts)
            rows.append(dict(line_id=line_id, area_km2=geom.area / 1e6, geometry=geom))
    return gpd.GeoDataFrame(rows, geometry="geometry", crs=crs)


# ----------------------------------------------------------------------------------
# Classification
# ----------------------------------------------------------------------------------
def classify(agg, p):
    agg = agg.copy()
    agg["eligible"] = agg.n_departures >= p["min_departures"]
    thr = agg.loc[agg.eligible, "underuse_index"].quantile(p["quantile"])
    agg["relative_underused"] = agg.underuse_index >= thr
    agg["stable"] = agg.stability >= p["min_stability"]
    agg["absolute_underused"] = (agg.occupancy < p["occ_max"]) & (agg.peak_load_factor < p["peak_max"])
    agg["underused"] = agg.eligible & agg.relative_underused & agg.stable & agg.absolute_underused

    # trust
    agg["flag_boundary"] = (agg.stops_outside_extent > 0) | (
        agg.min_terminus_dist_to_boundary_m < p["boundary_buffer"])
    agg["flag_trimmed"] = agg.trimmed_departure_share >= p["trimmed_share_max"]

    # AMOD suitability (lines without any passenger are trivially suitable)
    agg["amod_fleet_ok"] = agg.amod_fleet <= p["amod_fleet_max"]
    agg["amod_cost_ratio"] = agg.amod_vkm_ratio * p["amod_rel_cost"]
    agg["breakeven_rel_cost"] = 1.0 / agg.amod_vkm_ratio.replace(0, np.nan)
    agg["amod_efficient"] = agg.amod_cost_ratio.fillna(0) <= 1.0
    agg["amod_robust"] = (agg.amod_vkm_ratio_low * p["amod_rel_cost"]).fillna(0) <= 1.0  # even without pooling
    agg["amod_trips_ok"] = agg.median_trip_km.fillna(0) <= p["amod_trip_km_max"]
    agg["amod_suitable"] = agg.amod_fleet_ok & agg.amod_efficient & agg.amod_trips_ok

    agg["coverage_role"] = np.where(agg.sole_activity_share > p["sole_share_max"],
                                    "sole provider", "alternatives nearby")
    agg["amod_scheme"] = np.where(agg.feeder_share > p["feeder_share_max"],
                                  "stop-based feeder to rail", "door-to-door in service area")

    cat, reason, action = [], [], []
    for _, r in agg.iterrows():
        why, act = [], ""
        if not r.eligible:
            cat.append("LIMITED_SERVICE")
            why.append(f"{int(r.n_departures)} departures < {p['min_departures']}")
        elif r.underused:
            if r.flag_boundary:
                why.append("demand truncated by boundary")
            if r.flag_trimmed:
                why.append(f"{r.trimmed_departure_share:.0%} of departures on trimmed routes")
            if r.flag_boundary or r.flag_trimmed:
                cat.append("WATCH_UNRELIABLE")
                act = "re-assess with a re-cut scenario / full demand around the boundary"
            elif r.amod_suitable:
                cat.append("AMOD_CANDIDATE")
                if r.amod_demand_day > 0:
                    why.append(f"occupancy {r.occupancy:.0%}, fleet {int(r.amod_fleet)} veh, "
                               f"AMOD/bus cost ratio {r.amod_cost_ratio:.2f}, median trip {r.median_trip_km:.1f} km")
                else:
                    why.append("no passengers")
                why.append(f"coverage: {r.coverage_role}")
                act = f"replace with AMOD ({r.amod_scheme})"
            else:
                cat.append("UNDERUSED_KEEP_BUS")
                if not r.amod_fleet_ok:
                    why.append(f"AMOD fleet {int(r.amod_fleet)} > {p['amod_fleet_max']}")
                if not r.amod_efficient:
                    why.append(f"AMOD/bus cost ratio {r.amod_cost_ratio:.2f} at {p['amod_rel_cost']:.0%} relative "
                               f"cost per km (AMOD wins only below {r.breakeven_rel_cost:.0%})")
                if not r.amod_trips_ok:
                    why.append(f"median trip {r.median_trip_km:.1f} km")
                act = "keep as bus; reduce frequency or use smaller vehicles"
        elif r.relative_underused:
            cat.append("BORDERLINE")
            if not r.absolute_underused:
                why.append("not empty in absolute terms")
            if not r.stable:
                why.append(f"unstable ranking ({r.stability:.0%})")
        else:
            cat.append("ADEQUATE")
        reason.append("; ".join(why))
        action.append(act)
    agg["category"] = cat
    agg["reason"] = reason
    agg["suggested_action"] = action
    return agg


# ----------------------------------------------------------------------------------
# Output: geometry, map, figures
# ----------------------------------------------------------------------------------
def line_geometries(bus_routes, net_nodes, net_links, geom_csv):
    from shapely import wkt
    from shapely.geometry import LineString, MultiLineString

    needed = {l for r in bus_routes for l in r["links"]}
    geom = {}
    if geom_csv and Path(geom_csv).exists():
        df = pd.read_csv(geom_csv, dtype={"LinkId": str})
        df = df[df.LinkId.isin(needed)]
        geom = {k: wkt.loads(v) for k, v in zip(df.LinkId, df.Geometry)}

    by_line = defaultdict(set)
    for r in bus_routes:
        by_line[r["line_id"]].update(r["links"])
    result = {}
    for line_id, links in by_line.items():
        parts = []
        for l in links:
            if l in geom:
                parts.append(geom[l])
            elif l in net_links and net_links[l][0] in net_nodes and net_links[l][1] in net_nodes:
                parts.append(LineString([net_nodes[net_links[l][0]], net_nodes[net_links[l][1]]]))
        if parts:
            result[line_id] = MultiLineString([g for p_ in parts for g in (p_.geoms if hasattr(p_, "geoms") else [p_])])
    return result


def write_map(agg, geometries, stops, line_stops, boundary_gdf, areas, out_html, crs):
    import folium
    import geopandas as gpd

    gdf = gpd.GeoDataFrame(
        agg.reset_index().rename(columns={"index": "line_id"}),
        geometry=[geometries.get(l) for l in agg.index], crs=crs).dropna(subset=["geometry"])
    gdf4326 = gdf.to_crs(4326)
    bnd = boundary_gdf[["geometry"]].to_crs(4326)

    center = [bnd.geometry.union_all().centroid.y, bnd.geometry.union_all().centroid.x]
    fmap = folium.Map(location=center, zoom_start=11, tiles="OpenStreetMap", control_scale=True)
    folium.GeoJson(bnd, name="Scenario boundary",
                   style_function=lambda _: dict(color="#000000", weight=2, fill=False, dashArray="6 4")).add_to(fmap)

    for cat in DRAW_ORDER:
        sub = gdf4326[gdf4326.category == cat]
        if sub.empty:
            continue
        colour = CATEGORIES[cat][0]
        weight = {"AMOD_CANDIDATE": 6, "UNDERUSED_KEEP_BUS": 5, "WATCH_UNRELIABLE": 5, "BORDERLINE": 4}.get(cat, 2)
        opacity = 0.35 if cat in ("ADEQUATE", "LIMITED_SERVICE") else 0.9
        fields = ["line_name", "category", "suggested_action", "reason", "directions", "n_departures", "boardings",
                  "occupancy", "productivity", "peak_load_factor", "low_load_trip_share",
                  "underuse_index", "stability", "peak_pax_h_dir", "median_trip_km", "amod_fleet",
                  "amod_vkm_ratio", "coverage_role", "feeder_share"]
        view = sub[fields + ["geometry"]].copy()
        for c in ("occupancy", "peak_load_factor", "low_load_trip_share", "stability", "median_trip_km",
                  "amod_vkm_ratio", "feeder_share", "underuse_index"):
            view[c] = view[c].round(2)
        view["boardings"] = view["boardings"].round(0)
        view["productivity"] = view["productivity"].round(1)
        folium.GeoJson(
            view, name=f"{cat} ({len(sub)})",
            style_function=lambda _f, c=colour, w=weight, o=opacity: dict(color=c, weight=w, opacity=o),
            highlight_function=lambda _f: dict(weight=8, opacity=1.0),
            tooltip=folium.GeoJsonTooltip(
                fields=["line_name", "category", "occupancy", "peak_pax_h_dir", "amod_fleet", "boardings"],
                aliases=["Line", "Category", "Occupancy", "Peak pax/h/direction", "AMOD fleet", "Boardings/day"]),
            popup=folium.GeoJsonPopup(fields=fields, max_width=420)).add_to(fmap)

    # stops of candidate lines
    transformer = None
    try:
        from pyproj import Transformer
        transformer = Transformer.from_crs(crs, 4326, always_xy=True)
    except Exception:
        pass
    if areas is not None and len(areas):
        view = areas[["line_id", "line_name", "area_km2", "geometry"]].copy()
        view["area_km2"] = view.area_km2.round(1)
        folium.GeoJson(
            view.to_crs(4326), name="AMOD service areas (candidates)", show=False,
            style_function=lambda _f: dict(color="#d7191c", weight=1, fillColor="#d7191c", fillOpacity=0.15),
            tooltip=folium.GeoJsonTooltip(fields=["line_name", "area_km2"], aliases=["Line", "Area km2"])).add_to(fmap)

    stop_layer = folium.FeatureGroup(name="Stops of AMOD_CANDIDATE lines", show=False)
    for line_id in agg.index[agg.category == "AMOD_CANDIDATE"]:
        for s in line_stops.get(line_id, []):
            if s in stops and transformer:
                lon, lat = transformer.transform(stops[s]["x"], stops[s]["y"])
                folium.CircleMarker([lat, lon], radius=3, color="#d7191c", fill=True, fill_opacity=0.9,
                                    tooltip=f"{stops[s]['name']} ({agg.loc[line_id, 'line_name']})").add_to(stop_layer)
    stop_layer.add_to(fmap)

    legend = "".join(
        f'<div><span style="display:inline-block;width:14px;height:4px;background:{c};margin-right:6px;"></span>'
        f"<b>{k}</b>: {d} ({int((agg.category == k).sum())})</div>" for k, (c, d) in CATEGORIES.items())
    fmap.get_root().html.add_child(folium.Element(
        '<div style="position:fixed;bottom:24px;left:12px;z-index:9999;background:white;padding:8px 10px;'
        'border:1px solid #888;font:12px sans-serif;max-width:430px;">'
        f"<div style='font-weight:bold;margin-bottom:4px'>Bus lines: AMOD replacement screening</div>{legend}</div>"))
    folium.LayerControl(collapsed=False).add_to(fmap)
    fmap.save(str(out_html))


def write_figures(agg, geometries, boundary_gdf, out_dir):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    fig, ax = plt.subplots(figsize=(7.5, 6))
    for cat, (colour, _) in CATEGORIES.items():
        sub = agg[agg.category == cat]
        ax.scatter(sub.occupancy * 100, sub.productivity, s=18 + 60 * (cat == "AMOD_CANDIDATE"), c=colour,
                   alpha=0.85, label=f"{cat} ({len(sub)})", edgecolors="none")
    ax.set_xlabel("Occupancy: passenger-km / capacity-km [%]")
    ax.set_ylabel("Boardings per vehicle-hour")
    ax.set_xscale("symlog", linthresh=5)
    ax.set_yscale("symlog", linthresh=1)
    ax.legend(fontsize=8)
    ax.set_title("Bus line usage and AMOD screening")
    fig.tight_layout()
    fig.savefig(out_dir / "underused_bus_lines_scatter.png", dpi=150)
    plt.close(fig)

    fig, ax = plt.subplots(figsize=(8, 8))
    boundary_gdf.boundary.plot(ax=ax, color="black", linewidth=1, linestyle="--")
    for cat in DRAW_ORDER:
        colour = CATEGORIES[cat][0]
        for line_id in agg.index[agg.category == cat]:
            g = geometries.get(line_id)
            if g is None:
                continue
            for part in g.geoms:
                x, y = part.xy
                ax.plot(x, y, color=colour, linewidth=2.5 if cat in ("AMOD_CANDIDATE", "UNDERUSED_KEEP_BUS",
                        "WATCH_UNRELIABLE") else 0.8, alpha=0.4 if cat in ("ADEQUATE", "LIMITED_SERVICE") else 0.95)
    ax.set_aspect("equal")
    ax.set_axis_off()
    handles = [plt.Line2D([0], [0], color=c, lw=3, label=f"{k} ({int((agg.category == k).sum())})")
               for k, (c, _) in CATEGORIES.items()]
    ax.legend(handles=handles, loc="lower left", fontsize=8)
    ax.set_title("Bus line usage (CH1903+/LV95)")
    fig.tight_layout()
    fig.savefig(out_dir / "underused_bus_lines_map.png", dpi=150)
    plt.close(fig)


# ----------------------------------------------------------------------------------
# Main
# ----------------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--output-dir", required=True, help="simulation output directory")
    ap.add_argument("--scenario-dir", help="scenario input directory (default: parent of --output-dir)")
    ap.add_argument("--boundary", help="boundary shapefile (default: <scenario-dir>/Boundary/*.shp)")
    ap.add_argument("--out", help="result directory (default: <output-dir>/underused_bus_lines)")
    ap.add_argument("--sample-size", type=float, help="simulated population share (default: from output_config.xml)")
    ap.add_argument("--crs", default="EPSG:2056", help="CRS of the network and the boundary")
    for k, v in DEFAULTS.items():
        ap.add_argument("--" + k.replace("_", "-"), type=type(v), default=v)
    args = ap.parse_args()
    p = {k: getattr(args, k) for k in DEFAULTS}

    out_dir = Path(args.output_dir)
    scenario_dir = Path(args.scenario_dir) if args.scenario_dir else out_dir.parent
    res_dir = Path(args.out) if args.out else out_dir / "underused_bus_lines"
    res_dir.mkdir(parents=True, exist_ok=True)

    sample_size = args.sample_size or read_sample_size(out_dir)
    if not sample_size:
        sys.exit("Sample size not found in output_config.xml; pass --sample-size")
    log(f"Sample size {sample_size} -> scaling counts by {1 / sample_size:g}")

    log("Loading schedule, vehicles and network ...")
    stops, routes = load_schedule(out_dir / "output_transitSchedule.xml.gz")
    vehicle_cap = load_vehicle_capacity(out_dir / "output_transitVehicles.xml.gz")
    net_nodes, net_links = load_network(out_dir / "output_network.xml.gz")
    bus_routes = [r for r in routes if r["mode"] == "bus"]
    bus_line_ids = {r["line_id"] for r in bus_routes}
    log(f"  {len(bus_routes)} bus routes on {len(bus_line_ids)} lines, "
        f"{sum(len(r['deps']) for r in bus_routes)} bus departures")

    log("Loading passenger counts ...")
    pc = pd.read_csv(out_dir / "pt_passenger_counts.csv.gz", sep=";", dtype={"stop_id": str, "route_id": str})
    pc = pc[pc.route_id.isin({r["route_id"] for r in bus_routes})].copy()
    route_line = {r["route_id"]: r["line_id"] for r in bus_routes}
    pc["line_id"] = pc.route_id.map(route_line)
    bins = sorted({hms(t) for t in pc.time_bin.unique()})
    bin_seconds = int(np.median(np.diff(bins))) if len(bins) > 1 else 900
    log(f"  {len(pc)} bus count rows, bin width {bin_seconds // 60} min")

    lv = pd.read_csv(out_dir / "pt_link_volumes.csv.gz", sep=";", dtype={"linkId": str, "routeId": str})
    lv = lv[lv.routeId.isin(route_line)].copy()
    length_km = lv.linkId.map(lambda l: net_links[l][2] / 1000.0 if l in net_links else np.nan)
    lv["pass_km"] = lv.passengers * length_km
    log(f"  link volume rows without network link: {int(length_km.isna().sum())}")

    log("Reconstructing trips ...")
    trips = reconstruct_trips(pc, bus_routes, vehicle_cap, bin_seconds, p["match_gap"])

    line_names = {r["line_id"]: r["line_name"] for r in bus_routes}
    line_dirs = defaultdict(set)
    for r in bus_routes:
        if r["stops"]:
            line_dirs[r["line_id"]].add(f"{stops[r['stops'][0][0]]['name']} -> {stops[r['stops'][-1][0]]['name']}")
    line_dirs = {k: sorted(v)[:4] for k, v in line_dirs.items()}

    routes_df = route_table(bus_routes, net_links, vehicle_cap)
    agg, routes_df = line_metrics(routes_df, trips, lv, pc, line_names, line_dirs, sample_size, p)

    eligible = agg.index[agg.n_departures >= p["min_departures"]]
    log(f"Assessing {len(eligible)} of {len(agg)} bus lines (>= {p['min_departures']} departures)")
    idx = underuse_index(agg, eligible, p, WEIGHTS)
    agg = agg.join(idx)

    log("Computing context (redundancy, feeder role, boundary) ...")
    import geopandas as gpd
    bpath = args.boundary or next((scenario_dir / "Boundary").glob("*.shp"))
    boundary_gdf = gpd.read_file(bpath)
    if boundary_gdf.crs is None:
        boundary_gdf = boundary_gdf.set_crs(args.crs)
    boundary_gdf = boundary_gdf.to_crs(args.crs)
    boundary_geom = boundary_gdf.geometry.union_all()
    line_dep_totals = defaultdict(int)
    for r in routes:
        line_dep_totals[r["line_id"]] += len(r["deps"])
    ctx = context_metrics(routes, stops, line_dep_totals, pc, bus_line_ids, boundary_geom, p)
    agg = agg.join(ctx)

    log("Sizing an AMOD substitute from the PT legs ...")
    legs = load_bus_legs(out_dir / "output_legs.csv.gz", route_line, stops)
    agg = agg.join(amod_metrics(legs, agg, sample_size, p))

    line_stops = defaultdict(set)
    for r in bus_routes:
        line_stops[r["line_id"]].update(s for s, _, _ in r["stops"])
    areas = service_areas(line_stops, stops, agg.index, p["service_area_buffer"], args.crs)
    agg = agg.join(areas.set_index("line_id")[["area_km2"]].rename(columns={"area_km2": "service_area_km2"}))

    agg = classify(agg, p)
    agg = agg.sort_values(["category", "underuse_index"], ascending=[True, False])

    cols = ["line_name", "category", "suggested_action", "reason", "directions",
            # usage
            "n_departures", "n_routes", "length_km", "boardings", "sampled_boardings", "boardings_per_departure",
            "vehicle_hours", "vehicle_km", "productivity", "occupancy", "peak_load_factor", "low_load_trip_share",
            "underuse_index", "stability", "relative_underused", "absolute_underused", "stable", "eligible",
            # AMOD sizing
            "amod_demand_day", "peak_pax_h_dir", "median_trip_km", "p90_trip_km", "amod_fleet", "amod_fleet_low",
            "amod_vkm", "amod_vkm_ratio", "amod_vkm_ratio_low", "amod_cost_ratio", "breakeven_rel_cost",
            "amod_fleet_ok", "amod_efficient", "amod_robust", "amod_trips_ok",
            "amod_suitable", "amod_scheme", "service_area_km2",
            # coverage / role
            "coverage_role", "n_stops", "sole_provider_stops", "sole_provider_share", "sole_activity_share",
            "redundancy", "feeder_share",
            # trust
            "flag_boundary", "flag_trimmed", "stops_outside_extent", "min_terminus_dist_to_boundary_m",
            "trimmed_departure_share", "synthetic_km_share"]
    full = agg[cols].reset_index().rename(columns={"index": "line_id"})
    full.to_csv(res_dir / "bus_line_metrics.csv", index=False, float_format="%.4f")
    cand = full[full.category == "AMOD_CANDIDATE"].sort_values("underuse_index", ascending=False)
    cand.to_csv(res_dir / "amod_candidates.csv", index=False, float_format="%.4f")
    watch = full[full.category.isin(["WATCH_UNRELIABLE", "UNDERUSED_KEEP_BUS"])].sort_values(
        ["category", "underuse_index"], ascending=[False, False])
    watch.to_csv(res_dir / "underused_not_recommended.csv", index=False, float_format="%.4f")
    # how the candidate set reacts to the assumed AMOD cost level
    pool = full[full.eligible & full.relative_underused & full.stable & full.absolute_underused
                & ~full.flag_boundary & ~full.flag_trimmed & full.amod_fleet_ok & full.amod_trips_ok]
    sens = []
    for rel in (0.10, 0.15, 0.20, 0.25, 0.35, 0.50, 0.75, 1.00):
        ok = pool[(pool.amod_vkm_ratio.fillna(0) * rel) <= 1.0]
        sens.append(dict(amod_rel_cost=rel, n_amod_candidates=len(ok), lines=" ".join(ok.line_name.astype(str))))
    pd.DataFrame(sens).to_csv(res_dir / "amod_cost_sensitivity.csv", index=False)
    with open(res_dir / "parameters.json", "w") as fh:
        json.dump(dict(sample_size=sample_size, weights=WEIGHTS, **p), fh, indent=2)

    log("Writing map, service areas and figures ...")
    geometries = line_geometries(bus_routes, net_nodes, net_links, scenario_dir / "fribourg_network_geometry.csv")
    cand_areas = areas[areas.line_id.isin(cand.line_id)].merge(
        cand[["line_id", "line_name", "amod_scheme", "peak_pax_h_dir", "amod_fleet"]], on="line_id")
    if len(cand_areas):
        cand_areas.to_file(res_dir / "amod_candidate_service_areas.gpkg", driver="GPKG")
    write_map(agg, geometries, stops, line_stops, boundary_gdf, cand_areas,
              res_dir / "underused_bus_lines_map.html", args.crs)
    write_figures(agg, geometries, boundary_gdf, res_dir)

    log("\nCategory counts:")
    log(agg.category.value_counts().to_string())
    log("\nAMOD candidates by assumed AMOD cost per vehicle-km relative to the bus (reliable, underused, fleet/trip ok):")
    log(pd.DataFrame(sens)[["amod_rel_cost", "n_amod_candidates"]].to_string(index=False))
    log("\nAMOD candidates at amod_rel_cost = %.2f:" % p["amod_rel_cost"])
    show = cand[["line_name", "n_departures", "boardings", "occupancy", "peak_pax_h_dir", "median_trip_km",
                 "amod_fleet", "amod_vkm_ratio", "coverage_role", "amod_scheme"]]
    log(show.to_string(index=False, float_format=lambda v: f"{v:.2f}") if len(show) else "  none")
    log(f"\nResults in {res_dir}")


if __name__ == "__main__":
    main()
