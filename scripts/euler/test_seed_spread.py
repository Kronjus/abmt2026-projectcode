"""Test of seed_spread.py on small synthetic runs with two seeds. Run: python3 scripts/euler/test_seed_spread.py
Needs the local DRT stops (data/Fribourg_10pct/drt_s1_inputs, gitignored); skipped without them."""
import gzip
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
import run_outputs as ro  # noqa: E402

if not (ro.DRT_INPUTS / "drt_stops/drt_stops.csv").exists():
    print("skipped: no DRT stops in", ro.DRT_INPUTS)
    sys.exit(0)
x, y = ro.drt_stops()[0]
HEADER = "person;trip_id;main_mode;modes;start_x;start_y;end_x;end_y;first_pt_boarding_stop;last_pt_egress_stop\n"


def make(root, name, seed, area_pt, area_car, drt_waits=(), rejections=0):
    out = Path(root) / name / "output"
    (out / "meta").mkdir(parents=True)
    (out / "meta/run.txt").write_text(f"run={name}\nseed={seed}\n")
    rows, i = [], 0
    for mode, n, (sx, sy) in (("pt", area_pt, (x, y)), ("car", area_car, (x + 100, y)), ("pt", 50, (x + 9e4, y))):
        for _ in range(n):
            rows.append(f"{i};{i}_1;{mode};walk-{mode}-walk;{sx};{sy};{sx + 9e4};{sy};;\n")
            i += 1
    with gzip.open(out / "output_trips.csv.gz", "wt", encoding="utf-8") as f:
        f.write(HEADER + "".join(rows))
    (out / "output_drt_legs_drt.csv").write_text("personId;waitTime\n" + "".join(f"p;{w}\n" for w in drt_waits))
    (out / "output_drt_rejections_drt.csv").write_text("time;personIds\n" + "1;p\n" * rejections)
    return str(out.parent)


with tempfile.TemporaryDirectory() as tmp:
    # seed 1: area PT 100 -> 90 (-10), seed 2: 100 -> 80 (-20); 200 area trips each
    s0a = [make(tmp, "s0a_1", 1, 100, 100), make(tmp, "s0a_2", 2, 100, 100)]
    s1 = [make(tmp, "s1_1", 1, 90, 110, (60, 120), 2), make(tmp, "s1_2", 2, 80, 120, (300,), 0)]
    res = subprocess.run([sys.executable, str(HERE / "seed_spread.py"), "--s0a", *s0a, "--s1", *s1,
                          "--csv", f"{tmp}/t.csv"], capture_output=True, text=True, check=True)
    import pandas as pd
    t = pd.read_csv(f"{tmp}/t.csv", index_col=0)
    assert list(t.columns[:2]) == ["seed 1", "seed 2"], t.columns
    assert t.loc["area PT change [trips]", "seed 1"] == -10 and t.loc["area PT change [trips]", "seed 2"] == -20
    assert t.loc["area PT change [trips]", "mean"] == -15 and abs(t.loc["area PT change [trips]", "sd"] - 7.0711) < 1e-3
    assert t.loc["area PT change [pp]", "min"] == -10 and t.loc["area PT change [pp]", "max"] == -5   # 200 area trips
    assert t.loc["area PT trips S0a", "seed 1"] == 100                                                  # far trips excluded
    assert t.loc["S1 DRT requests", "seed 1"] == 4 and t.loc["S1 DRT rejection rate [%]", "seed 1"] == 50
    assert t.loc["S1 DRT mean wait [min]", "seed 1"] == 1.5 and t.loc["S1 DRT mean wait [min]", "seed 2"] == 5

    # a seed without its S0a partner is refused
    bad = subprocess.run([sys.executable, str(HERE / "seed_spread.py"), "--s0a", s0a[0], "--s1", *s1],
                         capture_output=True, text=True)
    assert bad.returncode != 0 and "seeds differ" in bad.stderr, bad.stderr
print("test_seed_spread: all checks passed")
