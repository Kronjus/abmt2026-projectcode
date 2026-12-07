"""Coverage of non-home activity locations by the DRT stops, by activity type and zone.

Reads the activities of the plans of the 10% sample (the locations residents actually visit), the
DRT stops (drt_stops.csv of GenerateDrtStops) and the drtPt parameters of the S1 config (town and
village centres, radii, coverage radius), so that there is one source of truth.

For every type (education, shop, leisure, work, other) and zone (town, corridor) it reports the share
of distinct locations and of visits that have a stop within the coverage radius, and lists the
uncovered clusters of at least --min-cluster locations (locations within --cluster-radius of each other).
Writes activity_coverage.txt and activity_coverage_uncovered.csv next to the stops. Adds no anchors.

Usage: python scripts/drtpt/activity_coverage.py [--data-dir data/Fribourg_10pct]
"""
import argparse
import collections
import csv
import gzip
import math
import xml.etree.ElementTree as ET
from pathlib import Path

TYPES = ["education", "shop", "leisure", "work", "other"]


def read_drtpt(config_path):
    root = ET.parse(config_path).getroot()
    for module in root.iter("module"):
        if module.get("name") == "drtPt":
            return {p.get("name"): p.get("value") for p in module.findall("param")}
    raise SystemExit("no drtPt module in " + str(config_path))


def coords(text):
    return [tuple(float(v) for v in pair.split(",")) for pair in text.split(";") if pair.strip()]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data-dir", default="data/Fribourg_10pct")
    ap.add_argument("--config", default="fribourg_config_s1.xml")
    ap.add_argument("--stops", default="drt_s1_inputs/drt_stops/drt_stops.csv")
    ap.add_argument("--population", default="fribourg_population.xml.gz")
    ap.add_argument("--min-cluster", type=int, default=3)
    a = ap.parse_args()
    d = Path(a.data_dir)

    p = read_drtpt(d / a.config)
    radius = float(p["coverageRadius"])
    cluster_radius = float(p["clusterRadius"])
    centres = [(c, True, float(p["townRadius"]) if i == 0 else float(p["villageCoreRadius"]))
               for i, c in enumerate(coords(p["townCentres"]))]
    centres += [(c, False, float(p["villageCoreRadius"])) for c in coords(p["corridorCentres"])]

    def zone(pt):
        best = None
        for c, town, r in centres:
            dist = math.hypot(pt[0] - c[0], pt[1] - c[1])
            if dist <= r and (best is None or dist < best[0]):
                best = (dist, "town" if town else "corridor")
        return best[1] if best else None

    with open(d / a.stops, encoding="utf-8") as f:
        stops = [(float(r["x"]), float(r["y"])) for r in csv.DictReader(f)]

    def nearest(pt):
        return min(math.hypot(pt[0] - s[0], pt[1] - s[1]) for s in stops)

    # distinct locations and visits per (type, zone)
    visits = collections.Counter()
    where = {}
    with gzip.open(d / a.population, "rt", encoding="utf-8") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            if el.tag == "activity" and el.get("type") in TYPES:
                pt = (float(el.get("x")), float(el.get("y")))
                z = zone(pt)
                if z:
                    key = (el.get("type"), z, el.get("facility") or "%.0f,%.0f" % pt)
                    visits[key] += 1
                    where[key] = pt
            if el.tag in ("activity", "person"):
                el.clear()

    out = ["COVERAGE OF NON-HOME ACTIVITY LOCATIONS (coverage radius %.0f m, %d stops)" % (radius, len(stops)),
           "Locations are the facilities the 10% sample visits in its plans; visits are plan activities.", ""]
    rows, uncovered_rows = [], []
    out.append("%-10s %-9s %9s %9s %12s %9s %9s" % ("type", "zone", "locations", "covered", "share loc.", "visits", "share vis."))
    for t in TYPES:
        for z in ("town", "corridor"):
            keys = [k for k in visits if k[0] == t and k[1] == z]
            if not keys:
                continue
            cov_loc = [k for k in keys if nearest(where[k]) <= radius]
            v_all = sum(visits[k] for k in keys)
            v_cov = sum(visits[k] for k in cov_loc)
            out.append("%-10s %-9s %9d %9d %11.1f%% %9d %8.1f%%" % (t, z, len(keys), len(cov_loc), 100.0 * len(cov_loc) / len(keys), v_all, 100.0 * v_cov / v_all))
            for k in keys:
                if k not in cov_loc:
                    uncovered_rows.append((t, z, k[2], where[k], visits[k], nearest(where[k])))

    # uncovered clusters of at least min-cluster locations (any type, with the type mix)
    out.append("")
    out.append("UNCOVERED CLUSTERS of at least %d locations (locations within %.0f m of each other)" % (a.min_cluster, cluster_radius))
    used = set()
    clusters = []
    for i, r in enumerate(uncovered_rows):
        if i in used:
            continue
        members = [j for j, o in enumerate(uncovered_rows) if j not in used and math.hypot(r[3][0] - o[3][0], r[3][1] - o[3][1]) <= cluster_radius]
        used.update(members)
        clusters.append([uncovered_rows[j] for j in members])
    clusters.sort(key=lambda c: -len(c))
    shown = 0
    for c in clusters:
        if len(c) < a.min_cluster:
            continue
        shown += 1
        cx = sum(r[3][0] for r in c) / len(c)
        cy = sum(r[3][1] for r in c) / len(c)
        mix = collections.Counter(r[0] for r in c)
        out.append("  (%.0f, %.0f) zone=%s locations=%d visits=%d nearest stop %.0f-%.0f m  types=%s" % (
            cx, cy, collections.Counter(r[1] for r in c).most_common(1)[0][0], len(c), sum(r[4] for r in c),
            min(r[5] for r in c), max(r[5] for r in c), dict(mix)))
    if not shown:
        out.append("  none")
    out.append("")
    out.append("Uncovered locations in total: %d, in clusters of at least %d: %d" % (
        len(uncovered_rows), a.min_cluster, sum(len(c) for c in clusters if len(c) >= a.min_cluster)))

    text = "\n".join(out)
    print(text)
    base = (d / a.stops).parent
    (base / "activity_coverage.txt").write_text(text + "\n", encoding="utf-8")
    with open(base / "activity_coverage_uncovered.csv", "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["type", "zone", "location", "x", "y", "visits", "nearest_stop_m"])
        for r in uncovered_rows:
            w.writerow([r[0], r[1], r[2], round(r[3][0]), round(r[3][1]), r[4], round(r[5])])


if __name__ == "__main__":
    main()
