"""Migration of the Fribourg 10% inputs to the current code (one documented step).

The data in data/Fribourg_10pct is older than the code on this branch. This script writes
migrated COPIES next to the originals; the original files are never modified, and the
output names are refused if they equal an input.

Outputs (in --data-dir):
  fribourg_config_s0.xml                    config for the S0 re-run (migrated baseline config)
  migrated/calibrated_dmc_parameters.yml    mode parameters of the build that produced S0, adapted

Changes, and nothing else:
  config  1. delete the four nested `activate` parameters of the sub-groups agentAscsCalibration,
             costCalibration, freespeedCalibration and subpopulationsCalibration of the module
             eqasim:networkCalibration (commit 32a9d1c moved activation to the module level, where
             the baseline config already has activate=true and calibrate="").
          2. point modeParametersPath at migrated/calibrated_dmc_parameters.yml.
  yml     3. delete the four parameters the code no longer has (commit 3a62a46, "ovgk as number"):
             pt.betaMediumService_u, pt.betaGoodService_u,
             pt.betaDestinationMediumService_u, pt.betaDestinationGoodService_u.
          4. add the four new PT quality terms, explicitly neutral (beta 0, exponent 1).

S1 is then produced from fribourg_config_s0.xml by AdaptConfigForDrtPt, so S0 and S1 differ only in
the DRT parts.
"""
import argparse
import re
import sys
from pathlib import Path

STALE_PSETS = {"agentAscsCalibration", "costCalibration", "freespeedCalibration", "subpopulationsCalibration"}
REMOVED_YML_KEYS = [
    "pt.betaMediumService_u", "pt.betaGoodService_u",
    "pt.betaDestinationMediumService_u", "pt.betaDestinationGoodService_u",
]
NEUTRAL_YML = """
# Added by migrate_fribourg_inputs.py: PT quality terms introduced by the "ovgk as number" utility.
# Neutral (beta 0) so that they do not change the utility. The old categorical service terms
# (betaMediumService_u etc.) no longer exist in the code and were removed above.
pt.betaHomePtQuality_u: 0.0
pt.betaDestinationPtQuality_u: 0.0
pt.homePtQualityExponent: 1.0
pt.destinationPtQualityExponent: 1.0
"""


def migrate_config(text: str):
    lines = text.split("\n")
    out, removed = [], []
    module, psets = None, []
    for i, line in enumerate(lines):
        m = re.match(r'\s*<module name="([^"]+)"', line)
        if m:
            module, psets = m.group(1), []
        m = re.match(r'(\s*)<parameterset type="([^"]+)"', line)
        if m:
            psets = [p for p in psets if len(p[0]) < len(m.group(1))] + [(m.group(1), m.group(2))]
        if "</parameterset>" in line:
            ind = re.match(r"\s*", line).group(0)
            psets = [p for p in psets if p[0] != ind]
        is_stale = ('name="activate"' in line and module == "eqasim:networkCalibration"
                    and psets and psets[-1][1] in STALE_PSETS)
        if is_stale:
            if out and out[-1].strip().startswith("<!--") and out[-1].strip().endswith("-->"):
                out.pop()  # the comment that belonged to the removed parameter
            removed.append(psets[-1][1])
            continue
        out.append(line)
    if sorted(removed) != sorted(STALE_PSETS):
        sys.exit(f"expected to remove one activate from each of {sorted(STALE_PSETS)}, removed {removed}")
    text = "\n".join(out)
    new, n = re.subn(r'(<param name="modeParametersPath" value=")calibrated_dmc_parameters\.yml(")',
                     r"\1migrated/calibrated_dmc_parameters.yml\2", text)
    if n != 1:
        sys.exit("modeParametersPath=calibrated_dmc_parameters.yml not found exactly once")
    return new, removed


def migrate_yml(text: str):
    lines, removed = [], []
    for line in text.split("\n"):
        key = line.split(":")[0].strip()
        if key in REMOVED_YML_KEYS:
            removed.append(line.strip())
            continue
        lines.append(line)
    if len(removed) != len(REMOVED_YML_KEYS):
        sys.exit(f"expected to remove {REMOVED_YML_KEYS}, removed {removed}")
    return "\n".join(lines).rstrip("\n") + "\n" + NEUTRAL_YML, removed


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data-dir", default="data/Fribourg_10pct")
    d = Path(ap.parse_args().data_dir)
    config_in, yml_in = d / "fribourg_config.xml", d / "calibrated_dmc_parameters.yml"
    config_out, yml_out = d / "fribourg_config_s0.xml", d / "migrated" / "calibrated_dmc_parameters.yml"
    for o, i in ((config_out, config_in), (yml_out, yml_in)):
        if o.resolve() == i.resolve():
            sys.exit(f"refusing to overwrite {i}")
    yml_out.parent.mkdir(exist_ok=True)

    # newline="" keeps the original line endings, so a diff against the original shows only the changes
    with open(config_in, encoding="utf-8", newline="") as f:
        new_config, removed_psets = migrate_config(f.read())
    with open(yml_in, encoding="utf-8", newline="") as f:
        new_yml, removed_keys = migrate_yml(f.read())
    with open(config_out, "w", encoding="utf-8", newline="") as f:
        f.write(new_config)
    with open(yml_out, "w", encoding="utf-8", newline="") as f:
        f.write(new_yml)
    print("config: removed nested activate in", removed_psets)
    print("yml: removed", removed_keys)
    print("wrote", config_out, "and", yml_out)


if __name__ == "__main__":
    main()
