package com.createardunautics.autopilot.flight;

/**
 * ArduPilot-style body-rate PID with feed-forward and D on the measured rate
 */
public final class RatePid {

    public double ff;      // surface per rad/s of demand
    public double kp;      // surface per rad/s of error
    public double ki;      // surface per rad of accumulated error
    public double kd;      // surface per rad/s² of measured acceleration
    public double sign = 1.0;

    private double integrator;
    private double lastRate = Double.NaN;
    private double filteredDeriv;

    // P and D slew in travel per second taken for ringing
    private static final double SLEW_MAX = 3.0;
    private static final double SLEW_TAU = 1.0;
    private static final double SLEW_DERATE = 1.5;
    private static final int SLEW_WINDOW = 10;
    private double lastPd = Double.NaN;
    private double slewEnvelope;
    private long clock;
    private final long[] upEvents = {Long.MIN_VALUE / 2, Long.MIN_VALUE / 2};
    private final long[] downEvents = {Long.MIN_VALUE / 2, Long.MIN_VALUE / 2};
    private int upIndex, downIndex;
    private boolean upStored, downStored;
    private double mod = 1.0;

    public double mod() {
        return mod;
    }

    // share of the surface and pitch needs all of it for the trim
    private final double integratorLimit;

    public RatePid() {
        this(0.25);
    }

    public RatePid(double integratorLimit) {
        this.integratorLimit = integratorLimit;
    }

    // near 3.3 Hz and light because the state has no noise
    private static final double DERIV_FILTER = 0.65;

    public void setGains(double ff, double kp, double ki, double kd, double sign) {
        this.ff = ff;
        this.kp = kp;
        this.ki = ki;
        this.kd = kd;
        this.sign = sign == 0.0 ? 1.0 : Math.signum(sign);
    }

    public double update(double demand, double measured, double dt, boolean allowIntegration) {
        return update(demand, measured, dt, allowIntegration, 0.0);
    }

    // added is surface put on top elsewhere in this loop's own sign
    public double update(double demand, double measured, double dt, boolean allowIntegration, double added) {
        double err = demand - measured;
        double deriv = Double.isNaN(lastRate) ? 0.0 : (measured - lastRate) / dt;
        lastRate = measured;
        filteredDeriv += (deriv - filteredDeriv) * DERIV_FILTER;
        double pd = kp * err - kd * filteredDeriv;
        mod = ringingGuard(pd, dt);
        double rest = ff * demand + pd * mod;
        if (allowIntegration) {
            double next = FlightState.clamp(integrator + err * ki * dt, -integratorLimit, integratorLimit);
            double unclamped = rest + next + added;
            // past a stop the integrator only steps back towards the travel
            if (Math.abs(unclamped) <= 1.0 || (next - integrator) * unclamped < 0.0) {
                integrator = next;
            }
        }
        return FlightState.clamp(sign * (rest + integrator), -1.0, 1.0);
    }

    private double ringingGuard(double pd, double dt) {
        clock++;
        if (Double.isNaN(lastPd)) {
            lastPd = pd;
            return 1.0;
        }
        double slew = (pd - lastPd) / dt;
        lastPd = pd;
        double decay = 1.0 - Math.min(dt / SLEW_TAU, 1.0);
        slewEnvelope = Math.min(Math.max(Math.abs(slew), decay * slewEnvelope), 10.0 * SLEW_MAX);
        if (!upStored && slew > SLEW_MAX) {
            upEvents[upIndex++ & 1] = clock;
            upStored = true;
            downStored = false;
        }
        if (!downStored && slew < -SLEW_MAX) {
            downEvents[downIndex++ & 1] = clock;
            downStored = true;
            upStored = false;
        }
        long oldest = Math.min(Math.min(upEvents[0], upEvents[1]), Math.min(downEvents[0], downEvents[1]));
        double input = slewEnvelope;
        long span = clock - oldest;
        if (span > 3L * SLEW_WINDOW) {
            input *= Math.exp(-(span - 3L * SLEW_WINDOW) * dt / SLEW_TAU);
        }
        return input > SLEW_MAX ? SLEW_MAX / (SLEW_MAX + SLEW_DERATE * (input - SLEW_MAX)) : 1.0;
    }

    public void reset() {
        reset(0.0);
    }

    public double held() {
        return integrator;
    }

    public void shift(double by) {
        if (Double.isFinite(by)) {
            integrator = FlightState.clamp(integrator + by, -integratorLimit, integratorLimit);
        }
    }

    // trim is in this loop's own sign
    public void reset(double trim) {
        integrator = FlightState.clamp(Double.isFinite(trim) ? trim : 0.0, -integratorLimit, integratorLimit);
        lastRate = Double.NaN;
        filteredDeriv = 0.0;
        lastPd = Double.NaN;
        slewEnvelope = 0.0;
        mod = 1.0;
        java.util.Arrays.fill(upEvents, Long.MIN_VALUE / 2);
        java.util.Arrays.fill(downEvents, Long.MIN_VALUE / 2);
        upStored = false;
        downStored = false;
    }
}
