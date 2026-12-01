package com.createardunautics.autopilot.flight;

/**
 * Watches flight quality and slowly adapts the stored gains in flight
 */
public final class TuneAdaptor {

    private static final int WINDOW = 60;
    private static final double RINGING_MOD = 0.8;
    private static final int RINGING_TICKS = 20;

    private final int[] ringTicks = new int[3];
    private final double[] demSum = new double[3];
    private final double[] achSum = new double[3];
    private final int[] satTicks = new int[3];
    private int windowTicks;

    private int climbShortTicks;
    private int sinkShortTicks;
    private double achievedClimbAvg;
    private double achievedSinkAvg;

    private int excessLiftTicks;
    public boolean liftExcess;

    private int lastWpIndex = -1;
    private double bestDist = Double.MAX_VALUE;
    private int noProgressTicks;
    public boolean needRetune;

    public boolean gainsChanged;

    // progress counts from here as coming round to a point first goes away from it
    public void legBegun() {
        bestDist = Double.MAX_VALUE;
        noProgressTicks = 0;
    }

    public void skip() {
        java.util.Arrays.fill(ringTicks, 0);
        java.util.Arrays.fill(demSum, 0.0);
        java.util.Arrays.fill(achSum, 0.0);
        java.util.Arrays.fill(satTicks, 0);
        windowTicks = 0;
        climbShortTicks = 0;
        sinkShortTicks = 0;
    }

    // mods are each rate loop's ringing guard share where 1 is not turned down
    public void observe(FlightState st, FlightGains gains, double pDem, double qDem, double rDem,
            double hdotDem, double throttle, boolean autoMode, int wpIndex, double wpDist,
            double surfAil, double surfElev, double surfRud, double rollMod, double pitchMod, double yawMod) {
        gainsChanged = false;
        windowTicks++;

        ring(0, rollMod);
        ring(1, pitchMod);
        ring(2, yawMod);

        track(0, pDem, st.p, surfAil);
        track(1, qDem, st.q, surfElev);
        track(2, rDem, st.r, surfRud);

        // wings level only as a banked climb always falls short and would ratchet climbMax down
        boolean wingsLevel = Math.abs(st.roll) < Math.toRadians(12);
        if (hdotDem > 1.5 && throttle > 0.93 && wingsLevel) {
            climbShortTicks = st.climbRate < hdotDem * 0.45 ? climbShortTicks + 1 : 0;
            achievedClimbAvg += (Math.max(st.climbRate, 0.2) - achievedClimbAvg) * 0.03;
            if (climbShortTicks > 100) {
                climbShortTicks = 0;
                double newMax = Math.max(2.5, achievedClimbAvg * 1.15);
                if (newMax < gains.climbMax * 0.9) {
                    gains.climbMax = newMax;
                    gains.sanitize();
                    gainsChanged = true;
                }
            }
        } else {
            climbShortTicks = 0;
        }
        if (hdotDem < -1.5 && throttle < 0.1 && wingsLevel) {
            sinkShortTicks = st.climbRate > hdotDem * 0.45 ? sinkShortTicks + 1 : 0;
            achievedSinkAvg += (Math.max(-Math.min(st.climbRate, -0.2), 0.2) - achievedSinkAvg) * 0.03;
            if (sinkShortTicks > 100) {
                sinkShortTicks = 0;
                double newMax = Math.max(2.0, achievedSinkAvg * 1.15);
                if (newMax < gains.sinkMax * 0.9) {
                    gains.sinkMax = newMax;
                    gains.sanitize();
                    gainsChanged = true;
                }
            }
        } else {
            sinkShortTicks = 0;
        }

        if (throttle < 0.15 && st.climbRate > hdotDem + 2.0) {
            excessLiftTicks++;
            if (excessLiftTicks > 60) {
                liftExcess = true;
                if (excessLiftTicks % 20 == 0 && gains.trimPitch > -0.15) {
                    gains.trimPitch -= 0.004;
                    gains.sanitize();
                    gainsChanged = true;
                }
            }
        } else {
            excessLiftTicks = Math.max(0, excessLiftTicks - 2);
            if (excessLiftTicks == 0) {
                liftExcess = false;
            }
        }

        if (autoMode) {
            if (wpIndex != lastWpIndex) {
                lastWpIndex = wpIndex;
                bestDist = wpDist;
                noProgressTicks = 0;
                needRetune = false;
            } else {
                if (wpDist < bestDist - 15.0) {
                    bestDist = wpDist;
                    noProgressTicks = 0;
                } else {
                    noProgressTicks++;
                    if (noProgressTicks > 600) {
                        needRetune = true;
                    }
                }
            }
        } else {
            noProgressTicks = 0;
        }

        if (windowTicks >= WINDOW) {
            finishWindow(gains);
        }
    }

    private void ring(int axis, double mod) {
        if (mod < RINGING_MOD) {
            ringTicks[axis]++;
        }
    }

    private void track(int axis, double dem, double achieved, double surface) {
        if (Math.abs(dem) > Math.toRadians(15)) {
            demSum[axis] += Math.abs(dem);
            achSum[axis] += Math.abs(achieved);
        }
        if (Math.abs(surface) >= 0.95) {
            satTicks[axis]++;
        }
    }

    private void finishWindow(FlightGains gains) {
        for (int axis = 0; axis < 3; axis++) {
            if (ringTicks[axis] >= RINGING_TICKS) {
                scalePd(gains, axis, 0.85);
                gainsChanged = true;
            } else if (demSum[axis] > Math.toRadians(15) * 20 && achSum[axis] < demSum[axis] * 0.5
                    && satTicks[axis] < WINDOW / 10) {
                // sluggish and not at the stops because FF cannot add authority a surface lacks
                scaleFf(gains, axis, 1.10);
                gainsChanged = true;
            }
            ringTicks[axis] = 0;
            demSum[axis] = 0;
            achSum[axis] = 0;
            satTicks[axis] = 0;
        }
        if (gainsChanged) {
            gains.sanitize();
        }
        windowTicks = 0;
    }

    // roll and pitch P stay above a fifth of the FF so the loop stays closed
    private static void scalePd(FlightGains gains, int axis, double k) {
        switch (axis) {
            case 0 -> { gains.rollP = Math.max(Math.max(0.03, gains.rollFf * 0.2), gains.rollP * k); gains.rollD *= k; }
            case 1 -> { gains.pitchP = Math.max(Math.max(0.03, gains.pitchFf * 0.2), gains.pitchP * k); gains.pitchD *= k; }
            default -> { gains.yawP = Math.max(0.02, gains.yawP * k); gains.yawD *= k; }
        }
    }

    // band round the tuned FF and no raise without one as an authority-short axis ratchets up
    private static void scaleFf(FlightGains gains, int axis, double k) {
        switch (axis) {
            case 0 -> gains.rollFf = band(gains.rollFf, k, gains.rollFfRef, 1.6);
            // pitch steps rang from 1.25 times what they accepted so the band stops there
            case 1 -> gains.pitchFf = band(gains.pitchFf, k, gains.pitchFfRef, 1.25);
            default -> gains.yawFf = band(gains.yawFf, k, gains.yawFfRef, 1.6);
        }
    }

    private static double band(double value, double k, double reference, double upper) {
        return reference > 0.01 ? Math.min(value * k, Math.max(value, reference * upper)) : value;
    }
}
