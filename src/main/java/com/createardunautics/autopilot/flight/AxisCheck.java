package com.createardunautics.autopilot.flight;

/**
 * What the ground check found from the sails for roll then pitch then yaw
 */
public record AxisCheck(double[] sign, double[] power, double[] damping, boolean[] crossed, double pitchM,
        double trimAoa, double liftC0, double liftC1, double liftC2, int sails, double trimA, double trimB, double trimLayout,
        double share, double probeSpeed, double probeIncidence, double rudRoll) {
}
