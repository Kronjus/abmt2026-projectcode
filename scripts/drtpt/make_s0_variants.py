"""Writes the two S0 variants that differ only in the new PT quality terms (config parameters only).

  S0a  the new terms at 0 (neutral): migrated/calibrated_dmc_parameters_s0a.yml, fribourg_config_s0a.xml
  S0b  the terms fitted to the old service-class values (fit_pt_quality.py), with the PT constant shift
       (pt.alpha_u):                  migrated/calibrated_dmc_parameters_s0b.yml, fribourg_config_s0b.xml

Both configs are copies of fribourg_config_s0.xml (the migrated baseline config) in which only
modeParametersPath differs. Seed, capacity factors and everything else are identical. Original line endings are kept.
Run migrate_fribourg_inputs.py first.
"""
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import fit_pt_quality as fit  # noqa: E402

DATA = Path("data/Fribourg_10pct")


def read(path):
    with open(path, encoding="utf-8", newline="") as f:
        return f.read()


def write(path, text):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


def set_param(text, key, value):
    pattern = re.compile(r"^" + re.escape(key) + r":.*$", re.MULTILINE)
    if not pattern.search(text):
        sys.exit(f"{key} not found in the parameter file")
    return pattern.sub(f"{key}: {value}", text, count=1)


def main():
    neutral = read(DATA / "migrated" / "calibrated_dmc_parameters.yml")
    write(DATA / "migrated" / "calibrated_dmc_parameters_s0a.yml", neutral)

    gh, ch, bh = fit.report("home", fit.OLD_HOME)
    gd, cd, bd = fit.report("destination", fit.OLD_DEST)
    b = neutral
    b = set_param(b, "pt.betaHomePtQuality_u", f"{bh:.6f}")
    b = set_param(b, "pt.homePtQualityExponent", f"{gh:.4f}")
    b = set_param(b, "pt.betaDestinationPtQuality_u", f"{bd:.6f}")
    b = set_param(b, "pt.destinationPtQualityExponent", f"{gd:.4f}")
    b = set_param(b, "pt.alpha_u", f"{ch + cd:.6f}")
    write(DATA / "migrated" / "calibrated_dmc_parameters_s0b.yml", b)

    config = read(DATA / "fribourg_config_s0.xml")
    for variant in ("s0a", "s0b"):
        new, n = re.subn(r'(<param name="modeParametersPath" value=")migrated/calibrated_dmc_parameters\.yml(")',
                         rf"\1migrated/calibrated_dmc_parameters_{variant}.yml\2", config)
        if n != 1:
            sys.exit("modeParametersPath not found exactly once")
        write(DATA / f"fribourg_config_{variant}.xml", new)
    print("wrote S0a and S0b parameter files and configs")


if __name__ == "__main__":
    main()
