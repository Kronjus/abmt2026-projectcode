"""Fits the new numeric PT quality terms to the old categorical service terms (variant S0b).

Old utility terms, as logged by the old S0 runs (run_60it.log, run_60it_rerun.log):
  home        good service (class A or B) +0.4275, medium (C or D) +0.2224, other (E, F, none) 0
  destination good service -0.0032,                medium         -0.0029,                       0

New terms (SwissPtDetailedUtilityEstimator, Utils.getPtQuality): q = 0 for A, 1 B, 2 C, 3 D, 4 for E, F or none;
  home        betaHomePtQuality_u        * q ** homePtQualityExponent        (0 for q = 0)
  destination betaDestinationPtQuality_u * q ** destinationPtQualityExponent (0 for q = 0)
plus a PT constant (pt.alpha_u), because the old terms had the worst class as reference (0) and the new ones have
class A as reference (0).

Each end is fitted separately by least squares over the five classes, unweighted, with its own level c_e:
  old(q) ~ c_e + beta_e * q ** gamma_e            (q = 0: c_e)
For a given gamma, (c_e, beta_e) is the linear least squares solution; gamma is searched on a fine grid between 0.5 and 3.
The PT constant is c_home + c_destination. Prints the fit, the residual per class and the parameter lines for the yml.
"""
import numpy as np

OLD_HOME = {0: 0.4275, 1: 0.4275, 2: 0.2224, 3: 0.2224, 4: 0.0}
OLD_DEST = {0: -0.0032, 1: -0.0032, 2: -0.0029, 3: -0.0029, 4: 0.0}
CLASS = "ABCDE"
# The exponent is restricted to a sensible range. Without it the destination fit (effects of about -0.003)
# runs to the edge of any range with a beta of zero, which is not a meaningful parameter set.
GAMMA_MIN, GAMMA_MAX = 0.5, 3.0


def fit(old):
    q = np.arange(5, dtype=float)
    y = np.array([old[i] for i in range(5)])
    best = None
    for gamma in np.arange(GAMMA_MIN, GAMMA_MAX + 1e-9, 0.01):
        x = np.where(q > 0, q ** gamma, 0.0)
        design = np.column_stack([np.ones(5), x])
        (c, beta), *_ = np.linalg.lstsq(design, y, rcond=None)
        rss = float(np.sum((design @ [c, beta] - y) ** 2))
        if best is None or rss < best[0] - 1e-15:
            best = (rss, gamma, c, beta)
    rss, gamma, c, beta = best
    fitted = np.array([c + (beta * qq ** gamma if qq > 0 else 0.0) for qq in q])
    return gamma, c, beta, y, fitted, rss


def report(name, old):
    gamma, c, beta, y, fitted, rss = fit(old)
    print(f"{name}: beta = {beta:.5f}, exponent = {gamma:.2f}, level c = {c:.5f}, residual sum of squares = {rss:.6f}")
    print("  class  old value  fitted  residual (fitted - old)")
    for i in range(5):
        print(f"  {CLASS[i]}      {y[i]:+.4f}    {fitted[i]:+.4f}  {fitted[i] - y[i]:+.4f}")
    return gamma, c, beta


if __name__ == "__main__":
    gh, ch, bh = report("home", OLD_HOME)
    print()
    gd, cd, bd = report("destination", OLD_DEST)
    print()
    print("yml lines for S0b:")
    print(f"pt.betaHomePtQuality_u: {bh:.6f}")
    print(f"pt.homePtQualityExponent: {gh:.4f}")
    print(f"pt.betaDestinationPtQuality_u: {bd:.6f}")
    print(f"pt.destinationPtQualityExponent: {gd:.4f}")
    print(f"pt.alpha_u: {ch + cd:.6f}   # = c_home + c_destination (old value of alpha_u was 0.0)")
    # the joint check over all 25 combinations of home and destination class
    worst = 0.0
    for qh in range(5):
        for qd in range(5):
            old = OLD_HOME[qh] + OLD_DEST[qd]
            new = (ch + cd) + (bh * qh ** gh if qh > 0 else 0.0) + (bd * qd ** gd if qd > 0 else 0.0)
            worst = max(worst, abs(new - old))
    print(f"largest deviation over the 25 (home, destination) class combinations: {worst:.4f} utility units")
