import gzip
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("check_s1_smoke.py")

PLANS_OK = """<population><person id="1"><plan selected="yes">
<activity type="home"/><leg mode="walk"><attributes><attribute name="routingMode">pt</attribute></attributes></leg>
<activity type="pt interaction"/><leg mode="drt"><attributes><attribute name="routingMode">pt</attribute></attributes></leg>
<activity type="pt interaction"/><leg mode="walk"><attributes><attribute name="routingMode">pt</attribute></attributes></leg>
<activity type="work"/></plan></person></population>"""
PLANS_BAD = PLANS_OK.replace('<leg mode="drt"><attributes><attribute name="routingMode">pt</attribute>',
                             '<leg mode="drt"><attributes><attribute name="routingMode">drt</attribute>')


def make(root, stuck=(), rejected=2, synthetic=False, plans=PLANS_OK):
    """stuck: leg modes of persons stuck at the end of the day (None: stuck in an activity, no leg mode)."""
    out = Path(root) / "output"
    (out / "ITERS" / "it.2").mkdir(parents=True)
    (out / "drt_utilisation.csv").write_text(
        "iteration,requests,accepted,rejected,rides,vehicles,service_hours,occupied_hours,vehicle_utilisation,"
        "mean_occupancy_when_occupied,committed_share,idle_share,requests_per_vehicle,mean_wait_s,stuck_agents\n"
        f"2,10,8,2,8,3,18,2,0.1,1.2,0.3,0.7,3.3,300.0,{len(stuck)}\n")
    (out / "drt_rejections.csv").write_text(
        "iteration,group,period,distanceClass,requests,rejections,rate\n2,town,1,0,10,2,0.2\n2,all,all,all,10,2,0.2\n")
    (out / "drt_startup_reroute.csv").write_text(
        "plans_checked,trips_rerouted,trips_with_drt,trips_without_drt\n100,61,50,11\n")
    events = ["<events>"] + ['<event time="1" type="PassengerRequest rejected" />'] * rejected
    for i, mode in enumerate(stuck):
        leg = f' legMode="{mode}"' if mode else ""
        events.append(f'<event time="108000.0" type="stuckAndAbort" person="{i}" link="l"{leg}  />')
    if synthetic:
        events.append('<event time="3" type="TransitDriverStarts" transitRouteId="drtsyn_a_b" />')
    events.append("</events>")
    with gzip.open(out / "ITERS" / "it.2" / "2.events.xml.gz", "wt") as f:
        f.write("\n".join(events))
    with gzip.open(out / "output_plans.xml.gz", "wt") as f:
        f.write(plans)
    return out


def run(root):
    return subprocess.run([sys.executable, "-I", str(SCRIPT), str(root)], capture_output=True, text=True)


class CheckS1Smoke(unittest.TestCase):
    def test_all_pass(self):
        with tempfile.TemporaryDirectory() as d:
            make(d)
            r = run(d)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("ALL CHECKS PASSED", r.stdout)

    def test_stuck_on_a_drt_leg_fails(self):
        for mode in ("drt", "drt_rejected"):
            with tempfile.TemporaryDirectory() as d:
                make(d, stuck=("pt", mode))
                r = run(d)
                self.assertEqual(r.returncode, 1, mode)
                self.assertIn("no agent stuck on a drt leg", r.stdout)

    def test_stuck_elsewhere_at_the_end_of_the_day_passes_and_is_reported(self):
        # agents still waiting for PT, walking or in an activity at the end of the day are not a DRT issue (S0 has
        # as many); they are reported, not failed
        with tempfile.TemporaryDirectory() as d:
            make(d, stuck=("pt", "walk", "car", None))
            r = run(d)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("4 persons stuck at the end of the day", r.stdout)

    def test_count_mismatch_fails(self):
        with tempfile.TemporaryDirectory() as d:
            out = make(d, rejected=3)
            self.assertEqual(run(d).returncode, 1)

    def test_synthetic_line_fails(self):
        with tempfile.TemporaryDirectory() as d:
            make(d, synthetic=True)
            self.assertEqual(run(d).returncode, 1)

    def test_wrong_routing_mode_fails(self):
        with tempfile.TemporaryDirectory() as d:
            make(d, plans=PLANS_BAD)
            r = run(d)
            self.assertEqual(r.returncode, 1)
            self.assertIn("routing mode pt", r.stdout)


if __name__ == "__main__":
    unittest.main()
