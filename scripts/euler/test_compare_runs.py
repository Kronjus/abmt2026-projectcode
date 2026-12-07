"""Test of compare_runs.py on small synthetic runs. Run: python3 scripts/euler/test_compare_runs.py"""
import csv
import gzip
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).parent


def write_trips(directory, counts):
    out = Path(directory) / "output"
    out.mkdir(parents=True)
    with gzip.open(out / "output_trips.csv.gz", "wt", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["person", "main_mode", "traveled_distance"])
        i = 0
        for mode, n in counts.items():
            for _ in range(n):
                w.writerow([i, mode, 1000.0])
                i += 1


def run(*args):
    return subprocess.run([sys.executable, str(HERE / "compare_runs.py"), *args], capture_output=True, text=True, check=True).stdout


with tempfile.TemporaryDirectory() as tmp:
    # 1000 trips: the reference shares exactly, then a variant that is 2 pp off, and one that is 5 pp off for pt
    exact = {"car": 438, "car_passenger": 119, "pt": 88, "walk": 178, "bike": 20, "truck": 157}
    close = {"car": 440, "car_passenger": 119, "pt": 108, "walk": 178, "bike": 20, "truck": 135}   # pt +2.0 pp
    far = {"car": 438, "car_passenger": 119, "pt": 138, "walk": 178, "bike": 20, "truck": 107}     # pt +5.0 pp
    for name, counts in (("ref", exact), ("close", close), ("far", far)):
        write_trips(Path(tmp) / name, counts)

    out = run("--reference-dir", f"{tmp}/ref", "--run", f"CLOSE={tmp}/close", "--run", f"FAR={tmp}/far")
    assert "CLOSE: all main modes within 3.0 pp" in out, out
    assert "FAR: NOT within 3.0 pp: pt +5.00 pp" in out, out
    assert "NEITHER" not in out, out
    assert "Variants within the criterion: CLOSE" in out, out

    out = run("--reference-dir", f"{tmp}/ref", "--run", f"FAR={tmp}/far")
    assert "NEITHER variant meets the criterion" in out, out

    # distances: 1000 m per trip, so person-km equals the number of trips
    assert "reference" in out and "diff %" in out, out
    car_line = [l for l in out.splitlines() if l.startswith("car ") and "|" in l and "km" not in l][-1]
    print(out)
print("compare_runs.py: all checks passed")
