#!/usr/bin/env python3
"""Map of the zones for which the DRT rejection rate (and the expected wait) is estimated.

The estimator pools by the zone of the ORIGIN stop (town or corridor) and by time of day. This draws the two zones
(the circles around the configured centres and the DRT stops of each zone) and, below the map, the rejection rates
of a run: the values the router and the mode choice saw in its last iteration, pooled over the previous iterations.

usage: map_zones.py [--run results/<run name>/output] [--out FILE]
"""
import argparse
import xml.etree.ElementTree as ET
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import contextily as ctx
import matplotlib.pyplot as plt
import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.patches import Circle

ROOT = Path(__file__).resolve().parents[2]
STOPS = ROOT / "data/Fribourg_10pct/drt_s1_inputs"
SWISSTOPO = "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.pixelkarte-grau/default/current/3857/{z}/{x}/{y}.jpeg"
COLOURS = {"town": "#d9730d", "corridor": "#12807a"}


def drtpt_params(run):
    root = ET.parse(run / "output_config.xml").getroot()
    module = next(m for m in root.iter("module") if m.get("name") == "drtPt")
    return {p.get("name"): p.get("value") for p in module.findall("param")}


def centres(text):
    return [tuple(map(float, pair.split(","))) for pair in text.split(";")]


def clock(seconds):
    return f"{int(seconds) // 3600:02d}:{int(seconds) % 3600 // 60:02d}"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--run", type=Path, default=ROOT / "results/s1_60it_seed518745/output")
    parser.add_argument("--out", type=Path, default=ROOT / "results/maps/drt_zones.png")
    args = parser.parse_args()

    params = drtpt_params(args.run)
    town, village_radius = centres(params["townCentres"]), float(params["villageCoreRadius"])
    # the first town centre is the main town, the others are hamlets (DrtPtConfigGroup.townCentres)
    circles = [("town", town[0], float(params["townRadius"]))]
    circles += [("town", c, village_radius) for c in town[1:]]
    circles += [("corridor", c, village_radius) for c in centres(params["corridorCentres"])]

    stops = pd.read_csv(STOPS / "drt_stops/drt_stops.csv")
    periods = pd.read_csv(STOPS / "service_periods.csv").set_index("period")
    cells = max(args.run.glob("drt_pseudo_cells_iter*.csv"), key=lambda p: int(p.stem.split("iter")[1]))
    rates = pd.read_csv(cells).set_index(["group", "period"])

    fig, (ax, table_ax) = plt.subplots(2, 1, figsize=(9, 11.5), gridspec_kw={"height_ratios": [6, 1]})
    for group, (x, y), radius in circles:
        ax.add_patch(Circle((x, y), radius, fc=COLOURS[group], alpha=.16, ec="none", zorder=2))
        ax.add_patch(Circle((x, y), radius, fc="none", ec=COLOURS[group], lw=1.8, zorder=3))
    for group, d in stops.groupby("group"):
        ax.scatter(d.x, d.y, s=18, c=COLOURS[group], edgecolors="white", linewidths=.6, zorder=4)

    xs = [c[0] + s * r for _, c, r in circles for s in (-1, 1)] + list(stops.x)
    ys = [c[1] + s * r for _, c, r in circles for s in (-1, 1)] + list(stops.y)
    ax.set_xlim(min(xs) - 2800, max(xs) + 2800)
    ax.set_ylim(min(ys) - 700, max(ys) + 700)
    ax.set_aspect("equal")
    ctx.add_basemap(ax, crs="EPSG:2056", source=SWISSTOPO, attribution="© swisstopo", zorder=0)
    ax.set_axis_off()
    ax.set_title("DRT zones used for the rejection rates", fontsize=14)
    count = stops.group.value_counts()
    ax.legend(handles=[Line2D([], [], marker="o", ls="", ms=10, color=COLOURS[g],
                              label=f"{g.capitalize()} zone ({count[g]} stops)") for g in COLOURS],
              loc="upper right", framealpha=.95)
    x0, y0 = ax.get_xlim()[0] + 500, ax.get_ylim()[0] + 700
    ax.plot([x0, x0 + 2000], [y0, y0], color="black", lw=3, zorder=5)
    ax.text(x0 + 1000, y0 + 200, "2 km", ha="center", va="bottom", zorder=5,
            bbox=dict(fc="white", ec="none", alpha=.85, pad=2))

    labels = [f"{clock(periods.begin_s[p])}-{clock(periods.end_s[p])}" for p in periods.index]
    values = [[f"{100 * rates.rejection[(g, p)]:.0f} %  (n={rates.rejection_nRequests[(g, p)]:.0f})"
               for p in periods.index] for g in COLOURS]
    table_ax.set_axis_off()
    table = table_ax.table(cellText=values, rowLabels=[g.capitalize() for g in COLOURS], colLabels=labels,
                           cellLoc="center", loc="center")
    table.scale(1, 1.6)
    table.auto_set_font_size(False)
    table.set_fontsize(10)
    for i, group in enumerate(COLOURS, start=1):
        table[i, -1].set_text_props(color=COLOURS[group], weight="bold")
    table_ax.set_title("Rejection rate by zone of the origin stop and time of day "
                       f"(n = requests pooled over {params['poolIterations']} iterations)", fontsize=10)

    args.out.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(args.out, dpi=200, bbox_inches="tight")
    print(f"saved {args.out}")


if __name__ == "__main__":
    main()
