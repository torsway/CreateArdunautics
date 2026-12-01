package com.createardunautics.autopilot.flight;

/**
 * Learns from flight how the wing's up force goes with speed and incidence
 */
public final class LiftIdent {

    private static final double FORGET = 0.9995;

    private AeroLaw law = AeroLaw.SABLE;
    private double c0, c1;
    private double p00 = 1.0E4, p01, p11 = 1.0E4;
    private double sLow = Double.NaN, sHigh = Double.NaN;
    private int samples;
    private boolean latched;

    private static final double SQ_NOISE = 6.0E-4;
    private static final double SQ_SPREAD_0 = 0.05, SQ_SPREAD_1 = 0.05, SQ_SPREAD_2 = 0.05;
    // forgetting per reading because an airframe is rebuilt now and then
    private static final double SQ_DRIFT = 1.0E-10;
    private final double[] sq = new double[3];
    private final double[][] sqP = new double[3][3];
    private double e0, e1, e2;
    private int sqSamples;

    public LiftIdent() {
        squareReset();
    }

    public void setLaw(AeroLaw law) {
        if (law == null) {
            law = AeroLaw.SABLE;
        }
        if (law.kind() != this.law.kind()) {
            reset();
        }
        this.law = law;
    }

    public AeroLaw law() {
        return law;
    }

    // c1's factor over c0's which is sin aoa under Sable's law
    private double shape(double v, double aoa) {
        if (!law.square()) {
            return Math.sin(aoa);
        }
        return law.normal(v * Math.sin(aoa)) / Math.max(law.lift(v), 1.0E-6);
    }

    // c2's factor over c0's under the lift fix
    private double straight(double v, double aoa) {
        return v * v * Math.sin(aoa) / Math.max(law.lift(v), 1.0E-6);
    }

    // force along the body's up axis per unit mass in m/s²
    public void update(double pressure, double speed, double aoa, double force) {
        if (law.square()) {
            if (!(speed > 3.0) || !(pressure > 0.02) || !Double.isFinite(aoa + force) || Math.abs(aoa) > 0.6) {
                return;
            }
            squareUpdate(pressure, speed, aoa, force);
            return;
        }
        if (!(pressure * speed > 1.0) || !Double.isFinite(aoa + force) || Math.abs(aoa) > 0.6) {
            return;
        }
        double y = force / (pressure * speed);
        double s = shape(speed, aoa);
        if (Double.isNaN(sLow)) {
            sLow = s;
            sHigh = s;
        } else {
            // the spread closes in slowly so old excursions stop counting
            double creep = spread() * 4.0E-4;
            sLow = Math.min(s, sLow + creep);
            sHigh = Math.max(s, sHigh - creep);
        }
        if (latched && sHigh - sLow < spread()) {
            // steady flight hides the split so the fit waits for the incidence to move
            return;
        }
        double g0 = p00 + p01 * s;
        double g1 = p01 + p11 * s;
        double denom = FORGET + g0 + g1 * s;
        double err = y - (c0 + c1 * s);
        c0 += g0 / denom * err;
        c1 += g1 / denom * err;
        double n00 = (p00 - g0 * g0 / denom) / FORGET;
        double n01 = (p01 - g0 * g1 / denom) / FORGET;
        double n11 = (p11 - g1 * g1 / denom) / FORGET;
        p00 = Math.min(n00, 1.0E6);
        p01 = n01;
        p11 = Math.min(n11, 1.0E6);
        samples++;
        if (!latched && measured()) {
            latched = true;
        }
    }

    private void squareUpdate(double pressure, double speed, double aoa, double force) {
        if (!loaded && !primed) {
            prime(pressure, speed, aoa, force);
            return;
        }
        double load = force / pressure;
        if (Double.isNaN(loadLow)) {
            loadLow = load;
            loadHigh = load;
        } else {
            loadLow = Math.min(load, loadLow + 2.0E-4);
            loadHigh = Math.max(load, loadHigh - 2.0E-4);
        }
        if (loadHigh - loadLow > LOAD_SPREAD && sqSamples > 200) {
            loaded = true;
        }
        double scale = 1.0 / (SQ_NOISE * pressure * Math.max(law.lift(speed), 1.0E-6));
        double y = force * scale;
        double[] x = {1.0 / SQ_NOISE, shape(speed, aoa) / SQ_NOISE, straight(speed, aoa) / SQ_NOISE};
        double[] g = new double[3];
        double denom = 1.0;
        for (int i = 0; i < 3; i++) {
            sqP[i][i] += SQ_DRIFT;
            g[i] = sqP[i][0] * x[0] + sqP[i][1] * x[1] + sqP[i][2] * x[2];
        }
        for (int i = 0; i < 3; i++) {
            denom += g[i] * x[i];
        }
        double err = y - (sq[0] * x[0] + sq[1] * x[1] + sq[2] * x[2]);
        if (sqSamples > 80 && Math.abs(err) > 12.0) {
            // far off what a seasoned fit expects so a transient and not the wing
            return;
        }
        double worth = Math.abs(err) > 4.0 ? 4.0 / Math.abs(err) : 1.0;
        for (int i = 0; i < 3; i++) {
            sq[i] += g[i] / denom * err * worth;
        }
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                sqP[i][j] -= g[i] * g[j] / denom;
            }
        }
        for (int i = 0; i < 3; i++) {
            sqP[i][i] = Math.max(sqP[i][i], 1.0E-14);
        }
        if (sqSamples < 1_000_000) {
            sqSamples++;
        }
        squareUse();
    }

    private static final double PRIME_NORMAL = 3.0, PRIME_STRAIGHT = 0.25;
    private static final int PRIME_SAMPLES = 40, PRIME_EARLY = 16;
    private int primeNeed = PRIME_SAMPLES;
    private double primeSum;
    private int primeCount;
    private boolean primed;
    private boolean flat;

    private void prime(double pressure, double speed, double aoa, double force) {
        double basis = law.lift(speed) * (1.0 + PRIME_NORMAL * shape(speed, aoa) + PRIME_STRAIGHT * straight(speed, aoa));
        if (!(basis > 1.0) || !(force > 0.0)) {
            return;
        }
        primeSum += force / (pressure * basis);
        if (++primeCount < primeNeed) {
            return;
        }
        double c = primeSum / primeCount;
        primeSum = 0.0;
        primeCount = 0;
        if (!(c > 0.002)) {
            return;
        }
        squareReset();
        sq[0] = c;
        sq[1] = PRIME_NORMAL * c;
        sq[2] = PRIME_STRAIGHT * c;
        sqP[0][0] = Math.pow(0.25 * c, 2);
        sqP[1][1] = Math.pow(2.0 * c, 2);
        sqP[2][2] = Math.pow(0.25 * c, 2);
        primed = true;
        squareUse();
    }

    // liftoff readings for the first guess only
    public void updateEarly(double pressure, double speed, double aoa, double force) {
        if (!law.square() || loaded || primed || !(speed > 3.0) || !(pressure > 0.02)
                || !Double.isFinite(aoa + force) || Math.abs(aoa) > 0.6) {
            return;
        }
        primeNeed = PRIME_EARLY;
        prime(pressure, speed, aoa, force);
        primeNeed = PRIME_SAMPLES;
        if (primed) {
            sqSamples = Math.max(sqSamples, 21);       // known at once with a climb to level off in seconds
        }
    }

    public boolean shown() {
        return !law.square() || loaded;
    }

    private void squareUse() {
        double a0 = sq[0], a1 = sq[1], a2 = sq[2];
        if (a1 < 0.0 && a2 < 0.0) {
            a0 = sq[0];
            a1 = 0.0;
            a2 = 0.0;
        } else if (a1 < 0.0) {
            double k = sq[1] / sqP[1][1];
            a0 = sq[0] - sqP[0][1] * k;
            a2 = Math.max(0.0, sq[2] - sqP[2][1] * k);
            a1 = 0.0;
        } else if (a2 < 0.0) {
            double k = sq[2] / sqP[2][2];
            a0 = sq[0] - sqP[0][2] * k;
            a1 = Math.max(0.0, sq[1] - sqP[1][2] * k);
            a2 = 0.0;
        }
        e0 = flat ? Math.max(a0, 0.0) : a0;
        e1 = a1;
        e2 = a2;
    }

    private void squareReset() {
        sq[0] = 0.0;
        sq[1] = 0.0;
        sq[2] = 0.0;
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                sqP[i][j] = 0.0;
            }
        }
        sqP[0][0] = SQ_SPREAD_0 * SQ_SPREAD_0;
        sqP[1][1] = SQ_SPREAD_1 * SQ_SPREAD_1;
        sqP[2][2] = SQ_SPREAD_2 * SQ_SPREAD_2;
        sqSamples = 0;
        loadLow = Double.NaN;
        loadHigh = Double.NaN;
        loaded = false;
        primed = false;
        flat = false;
        e0 = 0.0;
        e1 = 0.0;
        e2 = 0.0;
    }

    private double spread() {
        return 0.05;
    }

    private boolean measured() {
        return samples > 200 && sHigh - sLow > spread() && sane();
    }

    private boolean sane() {
        if (law.square()) {
            return (e0 > 0.002 || flat && e0 >= 0.0) && e1 >= 0.0 && e2 >= 0.0
                    && e1 * shape(30.0, 0.17) + e2 * straight(30.0, 0.17) > 0.02 * e0;
        }
        return c1 > 0.05 && c0 > -0.5 && c0 + c1 * 0.2 > 0.02;
    }

    // also true on a first guess under the lift fix
    public boolean known() {
        if (law.square()) {
            return (sqSamples > 200 || primed && sqSamples > 20) && sane() && determined();
        }
        return latched && sane();
    }

    private boolean determined() {
        double[] d = {0.0, shape(32.0, 0.14), straight(32.0, 0.14)};
        double value = sq[1] * d[1] + sq[2] * d[2];
        double var = 0.0;
        for (int i = 1; i < 3; i++) {
            for (int j = 1; j < 3; j++) {
                var += d[i] * sqP[i][j] * d[j];
            }
        }
        if (primed && !loaded) {
            return value > 0.0;
        }
        return (loaded || loadHigh - loadLow > LOAD_SPREAD) && value > 0.0 && Math.sqrt(Math.max(var, 0.0)) < 0.33 * value;
    }

    // m/s² of load spread before incidence can be told from speed
    private static final double LOAD_SPREAD = 1.4;
    private double loadLow = Double.NaN, loadHigh = Double.NaN;
    private boolean loaded;

    public double c0() {
        return law.square() ? e0 : c0;
    }

    public double c1() {
        return law.square() ? e1 : c1;
    }

    public double c2() {
        return law.square() ? e2 : 0.0;
    }

    // m/s² along the body's up axis per unit mass
    public double force(double pressure, double speed, double aoa) {
        if (law.square()) {
            return pressure * law.lift(speed) * (e0 + e1 * shape(speed, aoa) + e2 * straight(speed, aoa));
        }
        return pressure * law.lift(speed) * (c0 + c1 * shape(speed, aoa));
    }

    public double incidenceFor(double pressure, double speed, double force) {
        double v = Math.max(speed, 0.5);
        if (law.square()) {
            double lo = -0.5236, hi = 0.7754;
            if (force(pressure, v, lo) >= force) {
                return lo;
            }
            if (force(pressure, v, hi) <= force) {
                return hi;
            }
            for (int i = 0; i < 24; i++) {
                double mid = 0.5 * (lo + hi);
                if (force(pressure, v, mid) < force) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            return 0.5 * (lo + hi);
        }
        double s = (force / Math.max(pressure * speed, 0.1) - c0) / Math.max(c1, 1.0E-3);
        return Math.asin(FlightState.clamp(s, -0.5, 0.7));
    }

    // scanned up from slow as the force need not grow with speed
    public double speedFor(double pressure, double aoa, double force) {
        double below = 1.0;
        if (force(pressure, below, aoa) >= force) {
            return below;
        }
        for (double v = 1.5; v < 500.0; v *= 1.06) {
            if (force(pressure, v, aoa) >= force) {
                double lo = below, hi = v;
                for (int i = 0; i < 30; i++) {
                    double mid = 0.5 * (lo + hi);
                    if (force(pressure, mid, aoa) >= force) {
                        hi = mid;
                    } else {
                        lo = mid;
                    }
                }
                return hi;
            }
            below = v;
        }
        return Double.POSITIVE_INFINITY;
    }

    // m/s² per rad over three degrees each way as the lift fix slope at no incidence is near 0
    public double slope(double pressure, double speed, double aoa) {
        double d = 0.052;
        return (force(pressure, speed, aoa + d) - force(pressure, speed, aoa - d)) / (2.0 * d);
    }

    public double pathLag(double pressure, double speed, double aoa) {
        return speed / Math.max(slope(pressure, speed, aoa), 1.0E-3);
    }

    public void seed(double c0, double c1, int lawKind) {
        seed(c0, c1, 0.0, lawKind);
    }

    public void seed(double c0, double c1, double c2, int lawKind) {
        if (lawKind != law.kind()) {
            return;
        }
        if (law.square()) {
            if (!Double.isFinite(c0 + c1 + c2) || !(c0 >= 0.0) || c1 < 0.0 || c2 < 0.0 || !(c1 + c2 > 0.0)) {
                return;
            }
            squareReset();
            // a symmetric wing carries nothing at no incidence and sane() lets it
            flat = c0 < 0.002;
            sq[0] = c0;
            sq[1] = c1;
            sq[2] = c2;
            sqP[0][0] = Math.pow(0.1 * Math.max(c0, 0.005), 2);
            sqP[1][1] = Math.pow(0.2 * Math.max(c1, 0.01), 2);
            sqP[2][2] = Math.pow(0.2 * Math.max(c2, 0.002), 2);
            sqSamples = 201;
            loaded = true;
            squareUse();
            return;
        }
        if (c1 > 0.05) {
            this.c0 = c0;
            this.c1 = c1;
            p00 = 10.0;
            p11 = 10.0;
            p01 = 0.0;
            samples = 201;
            sLow = -0.1;
            sHigh = 0.1;
            latched = true;
        }
    }

    public void reset() {
        c0 = 0.0;
        c1 = 0.0;
        p00 = 1.0E4;
        p01 = 0.0;
        p11 = 1.0E4;
        sLow = Double.NaN;
        sHigh = Double.NaN;
        samples = 0;
        latched = false;
        squareReset();
    }
}
