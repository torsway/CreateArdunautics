package com.createardunautics.autopilot.flight;

/**
 * Learns from steady flight which elevator holds which incidence
 */
public final class TrimIdent {

    private static final double PRIOR_B = -1.0;
    private static final double SPREAD_A = 0.25, SPREAD_B = 1.5;
    private static final double NOISE = 0.004;
    // forgetting per reading because an airframe is rebuilt now and then
    private static final double DRIFT_A = 5.0E-8, DRIFT_B = 3.0E-6;

    private AeroLaw law = AeroLaw.SABLE;
    private double a, b = PRIOR_B;
    private double paa = SPREAD_A * SPREAD_A, pab, pbb = SPREAD_B * SPREAD_B;
    private int samples;
    // +1 for a tail and -1 for a foreplane
    private double layout = 1.0;

    public void setLaw(AeroLaw law) {
        if (law == null) {
            law = AeroLaw.SABLE;
        }
        if (law.kind() != this.law.kind()) {
            reset();
        }
        this.law = law;
    }

    private double push(double v, double incidence) {
        return law.normal(v * Math.sin(incidence)) / Math.max(law.lift(v), 1.0E-6);
    }

    private double moved(double v, double aoa, double effort, double travel) {
        double turn = layout * travel * effort;
        return Math.cos(turn) * push(v, aoa - turn);
    }

    // effort is the nose-up elevator as a share of travel and travel is in rad
    public void update(double speed, double aoa, double effort, double travel) {
        if (!(speed > 4.0) || !(travel > 0.02) || !Double.isFinite(aoa + effort) || Math.abs(aoa) > 0.5
                || Math.abs(effort) > 1.05) {
            return;
        }
        double y = moved(speed, aoa, effort, travel) / NOISE;
        double x0 = 1.0 / NOISE;
        double x1 = push(speed, aoa) / NOISE;
        paa = Math.min(paa + DRIFT_A, SPREAD_A * SPREAD_A);
        pbb = Math.min(pbb + DRIFT_B, SPREAD_B * SPREAD_B);
        double g0 = paa * x0 + pab * x1;
        double g1 = pab * x0 + pbb * x1;
        double denom = 1.0 + g0 * x0 + g1 * x1;
        double err = y - (a * x0 + b * x1);
        a += g0 / denom * err;
        b += g1 / denom * err;
        paa = Math.max(paa - g0 * g0 / denom, 1.0E-12);
        pab -= g0 * g1 / denom;
        pbb = Math.max(pbb - g1 * g1 / denom, 1.0E-12);
        if (samples < 1_000_000) {
            samples++;
        }
    }

    public boolean known() {
        return samples > 60 && Double.isFinite(a + b) && b < 0.9;
    }

    // early fit good for moving the elevator with the incidence but not for its limits
    public boolean ready() {
        return samples > 8 && Double.isFinite(a + b) && b < 0.9;
    }

    public double a() {
        return a;
    }

    public double b() {
        return b;
    }

    public double layout() {
        return layout;
    }

    // nose-up elevator share that holds this incidence and may come out past the travel
    public double elevatorFor(double speed, double aoa, double travel) {
        double v = Math.max(speed, 1.0);
        double want = a + b * push(v, aoa);
        // moved() falls with nose-up elevator on a tail and rises on a foreplane
        double lo = -1.6, hi = 1.6;
        boolean falling = moved(v, aoa, lo, travel) > moved(v, aoa, hi, travel);
        for (int i = 0; i < 22; i++) {
            double mid = 0.5 * (lo + hi);
            boolean above = moved(v, aoa, mid, travel) > want;
            if (above == falling) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }

    public double incidenceAt(double speed, double effort, double travel) {
        double v = Math.max(speed, 1.0);
        double lo = -0.6, hi = 0.7;
        double atLo = moved(v, lo, effort, travel) - a - b * push(v, lo);
        double atHi = moved(v, hi, effort, travel) - a - b * push(v, hi);
        if (atLo * atHi > 0.0) {
            return Math.abs(atLo) < Math.abs(atHi) ? lo : hi;
        }
        for (int i = 0; i < 22; i++) {
            double mid = 0.5 * (lo + hi);
            double at = moved(v, mid, effort, travel) - a - b * push(v, mid);
            if (at * atLo > 0.0) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }

    // elevator share per rad of incidence over 2 degrees each way as edge-on it is unbounded
    public double cost(double speed, double aoa, double travel) {
        double d = 0.035;
        return (elevatorFor(speed, aoa + d, travel) - elevatorFor(speed, aoa - d, travel)) / (2.0 * d);
    }

    public void seed(double a, double b, double layout, int lawKind, boolean exact) {
        if (lawKind != law.kind() || !Double.isFinite(a + b) || !(b < 0.9)) {
            return;
        }
        this.a = a;
        this.b = b;
        this.layout = layout < 0.0 ? -1.0 : 1.0;
        double trust = exact ? 0.05 : 0.3;
        paa = Math.pow(SPREAD_A * trust, 2);
        pbb = Math.pow(SPREAD_B * trust, 2);
        pab = 0.0;
        samples = 61;
    }

    public void reset() {
        a = 0.0;
        b = PRIOR_B;
        paa = SPREAD_A * SPREAD_A;
        pab = 0.0;
        pbb = SPREAD_B * SPREAD_B;
        samples = 0;
        layout = 1.0;
    }
}
