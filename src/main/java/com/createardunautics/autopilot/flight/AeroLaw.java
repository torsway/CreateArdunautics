package com.createardunautics.autopilot.flight;

/**
 * How a sail's speed turns into force under Sable's law or the lift fix
 */
public record AeroLaw(boolean square, double liftCap, double normalCap, double liftTune, double normalTune, double dragTune) {

    public static final AeroLaw SABLE = new AeroLaw(false, 0.0, 0.0, 1.0, 1.0, 1.0);

    public static AeroLaw liftFix(double liftTune, double normalTune, double dragTune, double normalCap, double liftCap) {
        return new AeroLaw(true, liftCap > 1.0 ? liftCap : 0.0, normalCap > 1.0 ? normalCap : 0.0,
                liftTune > 0.0 ? liftTune : 0.16, normalTune > 0.0 ? normalTune : 0.35, dragTune > 0.0 ? dragTune : 0.1);
    }

    public static final AeroLaw LIFT_FIX = liftFix(0.16, 0.35, 0.1, 50.0, 40.0);

    // speed term of a wing's own push the part that needs no incidence
    public double lift(double v) {
        if (!square) {
            return v;
        }
        double v2 = v * v;
        return liftCap > 0.0 ? v2 / (1.0 + v2 / (liftCap * liftCap)) : v2;
    }

    // speed term of the force across a sail's face for air speed u into it
    public double normal(double u) {
        if (!square) {
            return u;
        }
        double a = Math.abs(u);
        double f = normalCap > 0.0 ? a * a / (1.0 + (a / normalCap) * (a / normalCap)) : a * a;
        return Math.signum(u) * f;
    }

    // inverse of normal() held finite as the capped force nears its ceiling
    public double normalSpeed(double f) {
        if (!square) {
            return f;
        }
        double a = Math.abs(f);
        if (normalCap > 0.0) {
            double cap2 = normalCap * normalCap;
            a = a < 0.98 * cap2 ? a / (1.0 - a / cap2) : 49.0 * cap2;
        }
        return Math.signum(f) * Math.sqrt(a);
    }

    // speed term of a control surface's moment
    public double control(double v) {
        return square ? v * v : v;
    }

    // speed term of an axis's own damping besides the pressure
    public double damping(double v) {
        return square ? v : 1.0;
    }

    // factor on a weight-carrying speed for a pressure ratio new over old
    public double speedForPressure(double pressureRatio) {
        double r = Math.max(pressureRatio, 1.0E-3);
        return square ? 1.0 / Math.sqrt(r) : 1.0 / r;
    }

    public double speedForLoad(double loadRatio) {
        double r = Math.max(loadRatio, 1.0E-3);
        return square ? Math.sqrt(r) : r;
    }

    public int kind() {
        return square ? 1 : 0;
    }
}
