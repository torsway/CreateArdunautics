package com.createardunautics.autopilot.flight;

/**
 * Surface travel to effect and back under the lift fix where a small travel does little
 */
public final class SurfaceLaw {

    private SurfaceLaw() {
    }

    private static double push(AeroLaw law, double v, double incidence) {
        return law.normal(v * Math.sin(incidence)) / (v * v);
    }

    private static double pair(AeroLaw law, double v, double incidence, double turn) {
        return push(law, v, incidence + turn) - push(law, v, incidence - turn);
    }

    // travel share -1 to 1 with rest incidence and travel in rad
    public static double pairEffect(AeroLaw law, double speed, double incidence, double travel, double share) {
        if (!law.square() || !(travel > 0.02) || !(speed > 1.0)) {
            return share;
        }
        double whole = pair(law, speed, incidence, travel);
        if (!(whole > 1.0E-9)) {
            return share;
        }
        double s = FlightState.clamp(share, -1.0, 1.0);
        return pair(law, speed, incidence, travel * s) / whole;
    }

    public static double pairTravel(AeroLaw law, double speed, double incidence, double travel, double effect) {
        if (!law.square() || !(travel > 0.02) || !(speed > 1.0)) {
            return effect;
        }
        double whole = pair(law, speed, incidence, travel);
        if (!(whole > 1.0E-9)) {
            return effect;
        }
        double want = Math.min(Math.abs(effect), 1.0) * whole;
        double lo = 0.0, hi = 1.0;
        for (int i = 0; i < 20; i++) {
            double mid = 0.5 * (lo + hi);
            if (pair(law, speed, incidence, travel * mid) < want) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return Math.signum(effect) * 0.5 * (lo + hi);
    }

    // layout +1 when positive travel takes incidence off like a tail and -1 for a foreplane
    public static double singleEffect(AeroLaw law, double speed, double incidence, double travel, double layout, double share) {
        if (!law.square() || !(travel > 0.02) || !(speed > 1.0)) {
            return share;
        }
        double turn = (layout < 0.0 ? -1.0 : 1.0) * travel;
        double down = push(law, speed, incidence + turn);     // share -1
        double up = push(law, speed, incidence - turn);       // share +1
        double range = down - up;
        if (!(Math.abs(range) > 1.0E-9)) {
            return share;
        }
        double s = FlightState.clamp(share, -1.0, 1.0);
        return (down + up - 2.0 * push(law, speed, incidence - turn * s)) / range;
    }

    public static double singleTravel(AeroLaw law, double speed, double incidence, double travel, double layout, double effect) {
        if (!law.square() || !(travel > 0.02) || !(speed > 1.0)) {
            return effect;
        }
        double want = FlightState.clamp(effect, -1.0, 1.0);
        double lo = -1.0, hi = 1.0;
        if (singleEffect(law, speed, incidence, travel, layout, hi) <= singleEffect(law, speed, incidence, travel, layout, lo)) {
            return effect;
        }
        for (int i = 0; i < 22; i++) {
            double mid = 0.5 * (lo + hi);
            if (singleEffect(law, speed, incidence, travel, layout, mid) < want) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }
}
