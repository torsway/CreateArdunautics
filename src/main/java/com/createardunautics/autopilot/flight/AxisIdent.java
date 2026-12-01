package com.createardunautics.autopilot.flight;

/**
 * Watches one axis fly and works out what its surface is worth and how late it acts
 */
public final class AxisIdent {

    // ticks back to each fit's first tap
    private static final int[] FIRSTS = {2, 3, 4, 5};
    private static final int TAPS = 3;
    private static final double FORGET = 0.997;
    // travel in one tick that counts as brisk
    private static final double MOVED = 0.03;
    // ticks
    private static final int TAIL = 12;
    private static final double BETTER = 1.4;

    private final Fit[] fits;
    private Fit best;

    public AxisIdent() {
        fits = new Fit[FIRSTS.length];
        for (int i = 0; i < fits.length; i++) {
            fits[i] = new Fit(FIRSTS[i], TAPS, MOVED, TAIL, FORGET);
        }
        best = fits[0];
    }

    public AxisIdent(int first, int taps, double moved, int tail, double forget) {
        fits = new Fit[] {new Fit(first, taps, moved, tail, forget)};
        best = fits[0];
    }

    // pv scales the surface and press the damping and extraNow is in rad
    public void update(double surface, double pv, double press, double rateNow, double extraNow, boolean valid) {
        double least = Double.MAX_VALUE;
        for (Fit fit : fits) {
            fit.update(surface, pv, press, rateNow, extraNow, valid);
            if (fit.known()) {
                least = Math.min(least, fit.errEnergy);
            }
        }
        if (least == Double.MAX_VALUE) {
            return;
        }
        for (Fit fit : fits) {
            if (fit.known() && fit.errEnergy <= BETTER * least) {
                best = fit;
                return;
            }
        }
    }

    public boolean known() {
        return best.known();
    }

    // rad/s² per unit of travel signed by the linkage
    public double power(double pv) {
        return best.b * pv;
    }

    public double powerPerPv() {
        return best.b;
    }

    // 1/s per unit of press
    public double damping() {
        return best.a;
    }

    // per unit of pV and rad and negative on a stable pitch axis
    public double coupling() {
        return best.m;
    }

    public double delayTicks() {
        return best.delay;
    }

    public double sure() {
        return best.sure;
    }

    public double residual() {
        return best.residual;
    }

    public void reset() {
        for (Fit fit : fits) {
            fit.reset();
        }
        best = fits[0];
    }

    public void seed(double powerPerPv, double damping) {
        seed(powerPerPv, damping, 0.0);
    }

    public void seed(double powerPerPv, double damping, double coupling) {
        if (!(Math.abs(powerPerPv) > 1.0E-9)) {
            return;
        }
        for (Fit fit : fits) {
            fit.seed(powerPerPv, damping, coupling);
        }
        best = fits[0];
    }

    /** One fit with the taps first then the damping and the outside angle and the trim */
    private static final class Fit {

        private final int first, taps, n, hist, tail;
        private final double moved, forget;

        private final double[] cmd;
        private final double[] rate = new double[3];
        private final double[] extra = new double[3];
        private final double[] pvs = new double[3];
        private final double[] damped = new double[3];
        private int have;
        private int sinceMoved;

        private final double[] theta;
        private final double[][] cov;
        private final double[] phi;
        private final double[] pphi;
        private double residual = 1.0;
        private double errEnergy, moveEnergy;

        private double b, a, m;
        private double delay = 3.0;
        private double sure;
        private double seen;
        private int told;
        private double steady;

        Fit(int first, int taps, double moved, int tail, double forget) {
            this.first = first;
            this.taps = taps;
            this.moved = moved;
            this.tail = tail;
            this.forget = forget;
            n = taps + 3;
            hist = taps + first + 2;
            sinceMoved = tail + 1;
            cmd = new double[hist];
            theta = new double[n];
            cov = new double[n][n];
            phi = new double[n];
            pphi = new double[n];
            clear();
        }

        private void clear() {
            java.util.Arrays.fill(theta, 0.0);
            for (int i = 0; i < n; i++) {
                java.util.Arrays.fill(cov[i], 0.0);
                cov[i][i] = 1.0E6;
            }
            residual = 1.0;
            errEnergy = 0.0;
            moveEnergy = 0.0;
        }

        void update(double surface, double pv, double press, double rateNow, double extraNow, boolean valid) {
            System.arraycopy(cmd, 0, cmd, 1, hist - 1);
            cmd[0] = surface * pv;
            rate[2] = rate[1];
            rate[1] = rate[0];
            rate[0] = rateNow;
            extra[2] = extra[1];
            extra[1] = extra[0];
            extra[0] = extraNow * pv;
            pvs[2] = pvs[1];
            pvs[1] = pvs[0];
            pvs[0] = pv;
            damped[2] = damped[1];
            damped[1] = damped[0];
            damped[0] = press * rateNow;
            if (!valid || !Double.isFinite(surface + pv + rateNow + extraNow)) {
                have = 0;
                return;
            }
            if (++have < hist) {
                return;
            }
            double dt = 0.05;
            double z = rate[0] - 2.0 * rate[1] + rate[2];
            boolean brisk = false;
            double step = 0.0;
            for (int k = 0; k < taps; k++) {
                double dCmd = cmd[k + first] - cmd[k + first + 1];
                phi[k] = dt * dCmd;
                step += Math.abs(dCmd);
                brisk |= Math.abs(dCmd) > moved * Math.max(pv, 1.0);
            }
            sinceMoved = brisk ? 0 : sinceMoved + 1;
            if (sinceMoved > tail) {
                return;                                   // quiet flight teaches nothing and the fit would drift
            }
            phi[taps] = -dt * (damped[1] - damped[2]);
            phi[taps + 1] = dt * (extra[1] - extra[2]);
            phi[taps + 2] = dt * (pvs[1] - pvs[2]);

            double denom = forget;
            double predicted = 0.0;
            for (int i = 0; i < n; i++) {
                double s = 0.0;
                for (int j = 0; j < n; j++) {
                    s += cov[i][j] * phi[j];
                }
                pphi[i] = s;
                denom += phi[i] * s;
                predicted += theta[i] * phi[i];
            }
            double err = z - predicted;
            for (int i = 0; i < n; i++) {
                theta[i] += pphi[i] / denom * err;
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    cov[i][j] = (cov[i][j] - pphi[i] * pphi[j] / denom) / forget;
                }
            }
            errEnergy += (err * err - errEnergy) * 0.01;
            moveEnergy += (z * z - moveEnergy) * 0.01;
            residual = moveEnergy > 1.0E-14 ? Math.min(1.0, errEnergy / moveEnergy) : 1.0;

            double sum = 0.0, weight = 0.0, where = 0.0;
            for (int k = 0; k < taps; k++) {
                sum += theta[k];
                weight += Math.abs(theta[k]);
                where += Math.abs(theta[k]) * (k + first);
            }
            b = sum;
            delay = weight > 1.0E-12 ? where / weight : 3.0;
            a = FlightState.clamp(theta[taps], 0.0, 40.0);
            m = theta[taps + 1];
            seen = seen * forget + (brisk ? Math.abs(sum) * dt * step : 0.0);
            if (brisk) {
                told++;
                steady += (sum - steady) * 0.08;
            }
            double var = 0.0;
            for (int i = 0; i < taps; i++) {
                for (int j = 0; j < taps; j++) {
                    var += cov[i][j];
                }
            }
            double error = Math.sqrt(Math.max(var, 0.0) * Math.max(errEnergy, 1.0E-18));
            sure = Math.abs(b) / (error + 1.0E-12);
        }

        boolean known() {
            return told >= 20 && seen > Math.toRadians(0.3) && sure > 6.0 && residual < 0.5
                    && Math.abs(b - steady) < 0.3 * Math.abs(b);
        }

        void reset() {
            clear();
            have = 0;
            sinceMoved = tail + 1;
            seen = 0.0;
            told = 0;
            steady = 0.0;
            sure = 0.0;
            b = 0.0;
            a = 0.0;
            m = 0.0;
            delay = 3.0;
        }

        void seed(double powerPerPv, double damping, double coupling) {
            theta[taps + 1] = coupling;
            m = coupling;
            theta[Math.max(0, Math.min(taps - 1, 3 - first))] = powerPerPv;
            theta[taps] = damping;
            for (int i = 0; i < n; i++) {
                cov[i][i] = 30.0;
            }
            residual = 0.3;
            moveEnergy = 1.0E-6;
            errEnergy = 0.3E-6;
            b = powerPerPv;
            a = damping;
            delay = 3.0;
            seen = Math.toRadians(3.0);
            told = 20;
            steady = powerPerPv;
            sure = 8.0;
        }
    }
}
