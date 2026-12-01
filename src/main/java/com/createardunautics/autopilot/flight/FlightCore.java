package com.createardunautics.autopilot.flight;

import com.createardunautics.core.Lang;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Fixed-wing autopilot in the spirit of ArduPilot stepped exactly once per server tick
 */
public final class FlightCore {

    // Sable's gravity not 9.81
    private static final double G = 11.0;
    private static final double DT = 0.05;

    private static final double ROLL_RATE_MAX = Math.toRadians(120);
    private static final double PITCH_RATE_MAX = Math.toRadians(60);
    private static final double BANK_MAX = Math.toRadians(42);
    private static final double SIDESLIP_GAIN = 0.8;
    private static final double L1_PERIOD = 16.0;
    // command shaping so a 20 Hz loop on laggy servos does not ring
    private static final double ROLL_ACC_MAX = Math.toRadians(420);
    private static final double PITCH_ACC_MAX = Math.toRadians(220);
    private static final double YAW_ACC_MAX = Math.toRadians(160);
    private static final double SURFACE_SLEW = 0.22;                  // of full deflection per tick
    // faster than the cascade's for a four-tick relay but no full reversal in one tick
    private static final double TUNE_SLEW = 0.34;
    // radius round a strike target that the block's terrain sampler leaves out
    public static final double STRIKE_DIVE_BASE = 220.0;
    public static final double STRIKE_DIVE_SPEED_FACTOR = 4.0;
    private static final double FLOOR_RISE_PER_TICK = 0.35;
    private static final double PILOT_ALT_LEAD = 12.0;
    private static final double PILOT_CLIMB_RATE = 4.0;
    private static final double PILOT_BANK = Math.toRadians(30);
    private static final double FBWB_CAPTURE_BANK = Math.toRadians(5);
    private static final double FBWB_CAPTURE_VS = 1.0;
    private static final int FBWB_CAPTURE_TICKS = 100;
    // full travel per second so a tap asks for only a little
    private static final double FBWA_STICK_RATE = 2.5;
    private static final double FBWA_THROTTLE_RATE = 0.5;
    private static final double FBWA_PITCH_DOWN = Math.toRadians(2);
    private static final double FBWA_BANK_FLOOR = Math.toRadians(25);
    private static final double PATTERN_BANK = Math.toRadians(30);

    private final FlightState st = new FlightState();
    private final RatePid rollPid = new RatePid();
    // integrator reach is the full travel so it carries all the elevator trim
    private final RatePid pitchPid = new RatePid(1.0);
    private final RatePid yawPid = new RatePid();
    private final FlightGains gains = new FlightGains();
    private final AutotuneMachine tune = new AutotuneMachine();
    private final TuneAdaptor adaptor = new TuneAdaptor();
    private final LiftIdent lift = new LiftIdent();
    private final TrimIdent trimId = new TrimIdent();
    private double elevTravel = Math.toRadians(25.0);
    private double ailTravel = Math.toRadians(30.0);

    // under the lift fix in flight the rate loops ask for effect and SurfaceLaw gives travel
    private boolean shaped() {
        return st.law.square() && airborne && st.speed > 6.0;
    }

    private double shapeIncidence() {
        return FlightState.clamp(st.aoa, -0.35, 0.35);
    }


    private double trimSavedA = Double.NaN, trimSavedB = Double.NaN;
    private double lastVelX = Double.NaN, lastVelY, lastVelZ, lastLiftPress, lastLiftSpeed, lastLiftAoa, liftSaved;
    private long lastVelTick;
    // rad a default incidence limit stands inside gains.alphaMax
    private static final double LIFT_MARGIN = Math.toRadians(3.0);
    private double tecsBankFf;
    private double tecsBankAlpha;
    private double bankPitchNow, bankAlphaNow;
    private final AxisIdent identRoll = new AxisIdent();
    private final AxisIdent identPitch = new AxisIdent();
    private final AxisIdent identYaw = new AxisIdent();
    private int probeAxis = -1, probeTick, probeWait;
    private final int[] probeTries = new int[2];
    private boolean gainsDirty;

    private double curFloor = Double.NaN;
    private double smoothedFloor = Double.NaN;   // rises at a limited rate so a heightmap jump is a firm climb not a pull-up
    private boolean floorApply;
    private boolean terminalPhase;
    private int badSnapshotFrames;

    private double lastPDem, lastQDem, lastRDem, lastHdotDem;
    private double lastAil, lastElev, lastRud;

    private boolean strikeDive;
    private boolean strikeEmergency;
    private double strikeCruiseAlt = Double.NaN;
    private boolean strikeReattack;
    private double strikeBestDist = Double.MAX_VALUE;
    private double strikeMinGamma;
    private boolean attackEngaged;
    private boolean dropFired;
    private int strikeLogTicks;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("createardunautics-strike");

    private double throttleInt;
    private double pitchInt;

    // flight recorder mirrors but telHDem and telRollCmd are read by the control path too
    private double telHDem, telVDem, telVdotDem, telEbErr, telPitchCmd, telRollCmd;

    private final double[][] landPts = new double[3][2];
    private int landPtCount;
    private int landPtIndex;
    private double landRouteLeft = -1.0;
    private boolean landPlanned;
    private double landLegX, landLegZ;
    private double landRadius;

    // redstone 0 to 15 and 15 is the weakest hold
    private int gyroRollSig = 15;
    private int gyroPitchSig = 15;
    private int tuneGyroRoll = -1;
    private int tuneGyroPitch = -1;
    private int lastTunePhase = -1;

    private static final int VERIFY_TICK_CAP = 3600;
    private static final int MAX_TUNE_RECOVERIES = 6;
    private int tuneRecoveries;
    private boolean tuneExpectsSlow;
    private int lastTuneRestart = -1;
    private boolean tuneResuming;
    private int verifyTickCap = VERIFY_TICK_CAP;
    private final double[] verifyMinDist = new double[16];
    private final double[] verifyMinVert = new double[16];
    private double verifyLegLen = 300.0;
    // course fixed at the first scored flight so every flight is judged on the same one
    private double routeLeg, routeStep, routeRadius;
    private int routeDir;
    private boolean routeFrozen;
    private boolean throttleFloorOn;
    private final double[][] verifyPts = new double[8][3];
    private int verifyCount;
    private int verifyIndex;
    private int verifyEpoch = -1;
    private int verifyTicks;
    private double verifyPrevX, verifyPrevZ, verifyPrevAlt;
    private double verifyLatSq, verifyVertSq, verifySlipSum;
    private int verifyScoreCount;
    private double vTurnRadiusSum, vTurnSpeedSum, vTurnSinkSum;
    private int vTurnSamples;
    private double vClimbSeen, vSinkSeen;
    private int vClimbCount, vSinkCount;
    private boolean vClimbMeasured, vSinkMeasured;
    private double verifyPrevPrevX, verifyPrevPrevZ;
    private double vSpeedSum, vMaxSpeed;
    private int vSpeedCount;
    private int vAilSat, vElevSat, vRudSat;
    private static final double TUNE_MARGIN = 120.0;
    private static final double TUNE_BLIND_FLOOR = 150.0;
    private boolean tuneClimbIn;
    // working height of the session moved only by the terrain or a height it cannot hold
    private double tuneBaseAlt = Double.NaN;
    private boolean tuneBankFree = true;
    private int tuneLowTicks;
    private int tuneCornerTicks;
    private boolean protTripped;
    private boolean protPrevTripped;
    private boolean bankLimitOff;
    // bits 0 roll 1 pitch 2 yaw the tune drives itself so their PIDs do not integrate
    private int tuneOverrideMask;
    private boolean tuneVerifyActive;
    private double filteredVdot;
    private double lastSpeed = Double.NaN;
    private long lastSpeedTick;
    private boolean fbwbAltCapture, fbwbHdgCapture;
    private int fbwbAltTicks, fbwbHdgTicks;
    private double fbwaThrottle, fbwaRollStick, fbwaPitchStick;
    private double lastThrottleOut;

    private ApMode lastMode = ApMode.OFF;
    private double holdYaw, holdAlt;
    private int wpIndex;
    private double prevWpX, prevWpZ;
    private boolean hasPrevWp;
    private boolean loiterActive;
    private int loiterDir;                       // 1 or -1 and 0 until the orbit picks a side
    private double loiterCx, loiterCz, loiterAlt;
    private boolean loiterGiven;
    private FlightInput.Waypoint guidedLeg;
    private boolean tkGuided;
    private boolean forceFirstWp;
    private int rowsLeg = -1;
    private int rowsDone;
    private double tkPlanAlt = Double.NaN;
    private int tkResumeWp = -1;
    private List<Integer> firedOutputs = List.of();
    private FlightInput lastIn;
    private double turnFit = Double.NaN;
    private int tkPhase;
    private int tkTicks;
    private double tkYaw, tkStartAlt, tkGroundPitch;
    private int landPhase;
    private ApMode recoverReturn = ApMode.FBWB;
    private int recoverStable;
    private int recoverGround;

    private double cruise;
    private double vMinNow = 8.0;
    private double pressSlow = Double.NaN;
    private double vMaxNow = 30.0;
    private Component phase = Component.empty();

    public FlightOutput step(FlightInput in) {
        try {
            return doStep(in);
        } catch (Throwable t) {
            com.createardunautics.core.CrashGuard.rethrowIfFatal(t);
            com.createardunautics.core.CrashGuard.report("autopilot flight step", in.mode(), t);
            return FlightOutput.neutral(in.mode());
        }
    }

    private AxisCheck pendingCheck;

    // Hands over the ground check result on the same thread as step()
    public void groundCheck(AxisCheck check) {
        pendingCheck = check;
    }

    private double liftMark() {
        return st.law.square() ? lift.force(1.0, 30.0, 0.17) - lift.force(1.0, 30.0, 0.0) : lift.c1();
    }

    private int liftQuiet;

    private void lawWatch() {
        lift.setLaw(st.law);
        trimId.setLaw(st.law);
        if (gains.lawKind == st.law.kind()) {
            return;
        }
        // a tune belongs to the law it was flown under so under another the airframe is untuned again
        boolean had = gains.tunedRates || gains.tunedSpeed;
        gains.forgetTune();
        cruiseSettled = 0;
        if (had) {
            tune.note(Lang.tr("tune.law_changed"));
        }
        gains.trimA = Double.NaN;
        gains.trimB = Double.NaN;
        gains.thrustAcc = 0.0;
        thrustNum = 0.0;
        thrustDen = 0.0;
        java.util.Arrays.fill(thrustLagNum, 0.0);
        java.util.Arrays.fill(thrustLagDen, 0.0);
        thrustSaved = 0.0;
        trimId.reset();
        trimSavedA = Double.NaN;
        trimSavedB = Double.NaN;
        gains.lawKind = st.law.kind();
        gains.liftC0 = 0.0;
        gains.liftC1 = 0.0;
        gains.liftC2 = 0.0;
        liftSaved = 0.0;
        lift.reset();
        gains.rollIdB = 0.0;
        gains.rollIdA = 0.0;
        gains.pitchIdB = 0.0;
        gains.pitchIdA = 0.0;
        gains.pitchIdM = 0.0;
        gains.yawIdB = 0.0;
        gains.yawIdA = 0.0;
        gains.aoaZero = Double.NaN;
        gains.idGeom = 0;
        identRoll.reset();
        identPitch.reset();
        identYaw.reset();
        gainsDirty = true;
    }

    private double controlPv() {
        return st.pressure * st.law.control(Math.max(st.speed, 3.0));
    }

    private double dampP() {
        return st.pressure * st.law.damping(Math.max(st.speed, 3.0));
    }

    private FlightOutput doStep(FlightInput in) {
        if (in.snapshot() != null && in.snapshot().law() != null) {
            st.law = in.snapshot().law();
        }
        // estimators get the law before the load as they drop what was found under another law
        lift.setLaw(st.law);
        trimId.setLaw(st.law);
        if (in.gainsTag() != null) {
            gains.load(in.gainsTag());
            identRoll.reset();
            identPitch.reset();
            identYaw.reset();
            identRoll.seed(gains.rollIdB, gains.rollIdA);
            identPitch.seed(gains.pitchIdB, gains.pitchIdA, gains.pitchIdM);
            lift.reset();
            lift.seed(gains.liftC0, gains.liftC1, gains.liftC2, gains.lawKind);
            liftSaved = liftMark();
            thrustNum = 0.0;
            thrustDen = 0.0;
            java.util.Arrays.fill(thrustLagNum, 0.0);
            java.util.Arrays.fill(thrustLagDen, 0.0);
            thrustSaved = gains.thrustAcc;
            trimId.reset();
            trimId.seed(gains.trimA, gains.trimB, gains.trimLayout, gains.lawKind, false);
            trimSavedA = gains.trimA;
            trimSavedB = gains.trimB;
            java.util.Arrays.fill(probeTries, 0);
        }
        lawWatch();
        if (pendingCheck != null) {
            applyGroundCheck(pendingCheck);
            pendingCheck = null;
        }
        // NaN gate so one bad physics frame never latches into the loops' state
        if (!snapshotFinite(in.snapshot())) {
            if (++badSnapshotFrames == 1) {
                healShapingState();
            }
            return FlightOutput.neutral(in.mode());
        }
        badSnapshotFrames = 0;
        healShapingState();
        st.update(in.snapshot());
        lastIn = in;
        if (!gains.pressReal) {
            // an old save noted pressure off Sable's default curve so it is read again at that height
            if (gains.envPress > 0.05) {
                gains.envPress = st.pressureAt(63.0 - Math.log(Math.min(gains.envPress, 1.5)) / 0.004);
            }
            if (gains.identPress > 0.05) {
                gains.identPress = st.pressureAt(63.0 - Math.log(Math.min(gains.identPress, 1.5)) / 0.004);
            }
            gains.pressReal = true;
            gainsDirty = true;
        }
        if (in.limits() != null && in.limits().maxPitchDeflection() > 0.02) {
            elevTravel = in.limits().maxPitchDeflection();
        }
        if (in.limits() != null && in.limits().maxRollDeflection() > 0.02) {
            ailTravel = in.limits().maxRollDeflection();
        }

        // cruise pressure from the height flown to five seconds behind so a swing cannot feed on it
        if (Double.isNaN(pressSlow) || in.mode() == ApMode.OFF) {
            pressSlow = st.pressure;
        } else if (airborne && !Double.isNaN(tecsHgtLtd) && in.mode() != ApMode.TAKEOFF) {
            // held while climbing on full power so the thinner air's speed does not eat the climb
            double there = st.pressureAt(tecsHgtLtd);
            boolean spent = there < pressSlow && tecsThr > 0.97 && lastThrottleOut > 0.97;
            if (!spent) {
                pressSlow += (there - pressSlow) * 0.01;
            }
        } else {
            pressSlow += (st.pressure - pressSlow) * 0.0017;
        }
        watchTurn();
        if (st.speed < 3.0 && st.groundSpeed < 3.0) {
            airborne = false;
            groundAlt = st.posY;
            watchStand(in);
        } else if (!airborne && (Double.isNaN(groundAlt) || st.posY > groundAlt + 4.0)) {
            airborne = true;
        }

        // speed derivative every tick but only across fresh snapshots so a repeat adds no spike
        if (Double.isNaN(lastSpeed)) {
            lastSpeed = st.speed;
            lastSpeedTick = st.snapTime();
        } else if (st.snapFresh) {
            double elapsed = Math.max(1L, st.snapTime() - lastSpeedTick) * DT;
            double vdotRaw = (st.speed - lastSpeed) / elapsed;
            lastSpeed = st.speed;
            lastSpeedTick = st.snapTime();
            filteredVdot += (FlightState.clamp(vdotRaw, -60.0, 60.0) - filteredVdot) * 0.15;
        }

        speedSlow = Double.isNaN(speedSlow) ? st.speed : speedSlow + (st.speed - speedSlow) * 0.1;
        watchThrust(in.mode());
        if (st.snapFresh) {
            if (!Double.isNaN(lastVelX) && !airborne && st.law.square() && !lift.known() && in.mode() == ApMode.TAKEOFF
                    && tkPhase == 1 && st.posY > tkStartAlt + 0.8 && st.climbRate > 0.5 && st.speed > 5.0) {
                double elapsed = Math.max(1L, st.snapTime() - lastVelTick) * DT;
                double ax = (st.velX - lastVelX) / elapsed;
                double ay = (st.velY - lastVelY) / elapsed + G;
                double az = (st.velZ - lastVelZ) / elapsed;
                if (elapsed < 3.5 * DT) {
                    lift.updateEarly(0.5 * (st.pressure + lastLiftPress), 0.5 * (st.speed + lastLiftSpeed),
                            0.5 * (st.aoa + lastLiftAoa), ax * st.upX + ay * st.upY + az * st.upZ);
                }
            }
            if (!Double.isNaN(lastVelX) && airborne && st.speed > 5.0) {
                double elapsed = Math.max(1L, st.snapTime() - lastVelTick) * DT;
                double ax = (st.velX - lastVelX) / elapsed;
                double ay = (st.velY - lastVelY) / elapsed + G;
                double az = (st.velZ - lastVelZ) / elapsed;
                double up = ax * st.upX + ay * st.upY + az * st.upZ;
                // lift fix reads only steady flight with the elevator still as its sails count in the lift
                double noseRate = st.q * Math.cos(st.roll) - st.r * Math.sin(st.roll);
                boolean steady = Math.abs(noseRate) < Math.toRadians(3.0) && Math.abs(st.p) < Math.toRadians(20.0)
                        && Math.abs(st.aoa - aoaBase) < Math.toRadians(2.5) && Math.abs(lastElev * gains.pitchSign - elevBase) < 0.2
                        && tuneOverrideMask == 0 && probeAxis < 0;
                liftQuiet = steady ? liftQuiet + 1 : 0;
                boolean quiet = !st.law.square() || liftQuiet > 6;
                if (elapsed < 3.5 * DT && Math.abs(st.sideslip) < 0.35 && quiet) {
                    if (st.law.square()) {
                        lift.update(0.5 * (st.pressure + lastLiftPress), 0.5 * (st.speed + lastLiftSpeed),
                                0.5 * (st.aoa + lastLiftAoa), up);
                    } else {
                        lift.update(1.0, 0.5 * (st.pressure * st.speed + lastLiftPress * lastLiftSpeed),
                                0.5 * (st.aoa + lastLiftAoa), up);
                    }
                }
                if (lift.known() && Math.abs(liftMark() - liftSaved) > 0.15 * Math.max(liftSaved, st.law.square() ? 1.0E-4 : 0.05)) {
                    gains.liftC0 = lift.c0();
                    gains.liftC1 = lift.c1();
                    gains.liftC2 = lift.c2();
                    liftSaved = liftMark();
                    gainsDirty = true;
                }
            }
            lastVelX = st.velX;
            lastVelY = st.velY;
            lastVelZ = st.velZ;
            lastVelTick = st.snapTime();
            lastLiftPress = st.pressure;
            lastLiftSpeed = st.speed;
            lastLiftAoa = st.aoa;
        }
        if (lift.known() && st.speed > 4.0) {
            double lag = FlightState.clamp(lift.pathLag(st.pressure, st.speed, st.aoa), 0.1, 20.0);
            pathLagSlow = Double.isNaN(pathLagSlow) ? lag : pathLagSlow + (lag - pathLagSlow) * 0.02;
        } else {
            pathLagSlow = Double.NaN;
        }

        double rawFloor = in.terrainFloor();
        if (!Double.isFinite(rawFloor)) {
            rawFloor = Double.NaN;
        }
        if (Double.isNaN(rawFloor)) {
            smoothedFloor = Double.NaN;
        } else if (Double.isNaN(smoothedFloor) || rawFloor < smoothedFloor) {
            smoothedFloor = rawFloor;
        } else {
            smoothedFloor = Math.min(rawFloor, smoothedFloor + FLOOR_RISE_PER_TICK);
        }
        curFloor = smoothedFloor;
        floorApply = true;
        bankLimitOff = false;
        terminalPhase = false;
        lastHdotDem = 0;
        telHDem = Double.NaN;          // set only when a TECS phase runs this tick
        tuneGyroRoll = -1;
        tuneGyroPitch = -1;
        double ffSched = 1.0;
        double pdSched = 1.0;
        if (gains.identSpeed > 3.0 && st.speed > 3.0) {
            // feed-forward goes by the speed and P I D by the law's control term and the pressure
            double speedRatio = gains.identSpeed / st.speed;
            double pressRatio = gains.identPress > 0.05 ? gains.identPress / st.pressure : 1.0;
            ffSched = FlightState.clamp(speedRatio, 0.5, 2.5);
            pdSched = FlightState.clamp(st.law.control(gains.identSpeed) / st.law.control(st.speed) * pressRatio, 0.4, 3.0);
        }
        double pv = controlPv();
        boolean identFlown = !gains.tunedRates && !(in.mode() == ApMode.AUTOTUNE && tuneRatesSet);
        double[] seen = identFlown ? identifiedGains(0, pv) : null;
        if (seen != null) {
            rollPid.setGains(seen[0], seen[1], seen[2], seen[3], gains.rollSign);
        } else {
            rollPid.setGains(gains.rollFf * ffSched, gains.rollP * pdSched, gains.rollI * pdSched,
                    gains.rollD * pdSched, gains.rollSign);
        }
        seen = identFlown ? identifiedGains(1, pv) : null;
        if (seen != null) {
            pitchPid.setGains(seen[0], seen[1], seen[2], seen[3], gains.pitchSign);
        } else {
            pitchPid.setGains(gains.pitchFf * ffSched, gains.pitchP * pdSched, gains.pitchI * pdSched,
                    gains.pitchD * pdSched, gains.pitchSign);
        }
        seen = identFlown && gains.yawIdB != 0.0 ? identifiedGains(2, pv) : null;
        if (seen != null) {
            yawPid.setGains(Math.min(seen[0], 4.0), Math.min(seen[1], 3.0), Math.min(seen[2], 1.5), seen[3], gains.yawSign);
        } else {
            yawPid.setGains(gains.yawFf * ffSched, gains.yawP * pdSched, gains.yawI * pdSched,
                    gains.yawD * pdSched, gains.yawSign);
        }
        if (!gains.tunedSpeed && !(in.mode() == ApMode.AUTOTUNE && (tune.cruiseMeasured() || envStep >= 1))) {
            provisionalEnvelope(in);
        }
        double thin = gains.envPress > 0.05 ? FlightState.clamp(st.law.speedForPressure(st.pressure / gains.envPress), 0.6, 2.0) : 1.0;
        // the stall goes with this moment's air and the cruise with pressSlow
        double cruiseThin = gains.envPress > 0.05 ? FlightState.clamp(st.law.speedForPressure(pressSlow / gains.envPress), 0.6, 2.0) : 1.0;
        vMinNow = gains.vMin * thin;
        double top = Math.max(gains.vMax * (gains.vMaxAuth ? cruiseThin : 1.0), vMinNow * 1.25);
        vMaxNow = top;
        // cruise floor in the cruise's own air and never under 1.08 times this moment's stall
        double floor = Math.max(gains.cruiseFloor() * cruiseThin, vMinNow * 1.08);
        cruise = in.cruiseOverride() > 1.0
                ? FlightState.clamp(in.cruiseOverride(), floor, Math.max(floor, top))
                : FlightState.clamp(gains.cruise * cruiseThin, floor, Math.max(floor, top * 0.97));

        ApMode mode = in.mode();
        if (mode != ApMode.AUTOTUNE && mode != ApMode.RECOVER) {
            tuneResuming = false;
        }
        if (mode != lastMode) {
            enterMode(mode, in);
        }
        lastMode = mode;

        boolean inTerminalDive = mode == ApMode.AUTO && in.oneWay() && !in.waypoints().isEmpty()
                && wpIndex >= in.waypoints().size() - 1;

        if (mode != ApMode.OFF && mode != ApMode.RECOVER && !inTerminalDive
                && !(mode == ApMode.TAKEOFF && tkPhase == 0)
                && !(mode == ApMode.LAND && landPhase >= 2)) {
            // not in FBWA the pilot has the throttle there
            boolean slowTrigger = airborne && st.speed < vMinNow * 0.85 && st.speed > 2.0
                    && !(mode == ApMode.AUTOTUNE && tuneExpectsSlow) && mode != ApMode.FBWA;
            // a tune is taken out of at 55 degrees well past any bank its tests ask
            boolean extreme = Math.abs(st.roll) > Math.toRadians(mode == ApMode.AUTOTUNE ? 55 : 80)
                    || st.pitch < Math.toRadians(-50)
                    || st.pitch > Math.toRadians(65)
                    || slowTrigger;
            if (extreme) {
                if (mode == ApMode.AUTOTUNE) {
                    tuneRecoveries++;
                    tune.suspend();
                    tuneResuming = tuneRecoveries <= MAX_TUNE_RECOVERIES;
                    recoverReturn = tuneResuming ? ApMode.AUTOTUNE : ApMode.FBWB;
                } else {
                    recoverReturn = mode;
                }
                mode = ApMode.RECOVER;
                enterMode(mode, in);
                lastMode = mode;
            }
        }

        tuneOverrideMask = 0;
        bankPitchNow = 0.0;
        bankAlphaNow = 0.0;
        firedOutputs = List.of();
        Surfaces out = switch (mode) {
            case FBWA -> fbwa(in);
            case FBWB -> fbwb(in);
            case AUTO -> auto(in);
            case TAKEOFF -> takeoff(in);
            case LAND -> land(in);
            case AUTOTUNE -> autotune(in);
            case RECOVER -> recover();
            case LOITER -> loiterHold(in);
            case GUIDED -> guided(in);
            default -> neutralSurfaces();
        };
        if (mode != ApMode.FBWA && mode != ApMode.OFF) {
            out.throttle = Math.min(out.throttle, thrCap);
        }
        lastThrottleOut = out.throttle;
        identify(in, mode, out);
        if (mode != ApMode.AUTOTUNE) {
            adaptCruise(in, mode, out.throttle, !gains.tunedSpeed);
        }

        // no adaptation in FBWA where the pilot flies the throttle and the attitude
        if (mode != ApMode.OFF && mode != ApMode.AUTOTUNE && mode != ApMode.FBWA) {
            adaptor.observe(st, gains, lastPDem, lastQDem, lastRDem, lastHdotDem, out.throttle,
                    mode == ApMode.AUTO && !loiterActive && !comingRound, wpIndex, out.dist, lastAil, lastElev, lastRud,
                    rollPid.mod(), pitchPid.mod(), yawPid.mod());
            if (adaptor.gainsChanged) {
                gainsDirty = true;
            }
        } else if (mode == ApMode.FBWA) {
            adaptor.skip();
        }

        // drop radius measured flat since a target lies below the aircraft
        boolean dropActive = false;
        if (!in.waypoints().isEmpty() && in.dropRadius() > 0.5) {
            FlightInput.Waypoint last = in.waypoints().get(in.waypoints().size() - 1);
            double dx = last.x() - st.posX;
            double dz = last.z() - st.posZ;
            dropActive = dx * dx + dz * dz < in.dropRadius() * in.dropRadius();
            if (dropActive) {
                dropFired = true;
            }
        }

        double distRunway = -1.0;
        if (in.runway() != null && in.runway().valid()) {
            double dx = in.runway().startX() - st.posX;
            double dz = in.runway().startZ() - st.posZ;
            distRunway = Math.sqrt(dx * dx + dz * dz);
        }

        gyroSignals(in, mode);

        CompoundTag gainsTag = null;
        if (gainsDirty) {
            gainsTag = new CompoundTag();
            gains.save(gainsTag);
            gainsDirty = false;
        }
        // only a running tune writes the surface travel limits and 0 leaves the block's own
        boolean publishLimits = mode == ApMode.AUTOTUNE;
        return new FlightOutput(out.aileron, out.elevator, out.rudder, out.throttle,
                out.newMode != null ? out.newMode : mode, wpIndex, phase, terminalStatus(in, mode),
                gains.tunedRates, gains.tunedSpeed, st.speed, st.posY, out.dist, gainsTag,
                dropActive, distRunway, adaptor.needRetune, adaptor.liftExcess,
                gyroRollSig, gyroPitchSig,
                publishLimits ? gains.deflRoll : 0.0,
                publishLimits ? gains.deflPitch : 0.0,
                publishLimits ? gains.deflYaw : 0.0,
                firedOutputs);
    }

    private Component terminalStatus(FlightInput in, ApMode mode) {
        return switch (mode) {
            case AUTO -> Lang.tr("hud.terminal.status.wp", Math.min(wpIndex + 1, in.waypoints().size()), in.waypoints().size());
            case FBWA -> Lang.tr("hud.terminal.status.fbwa", throttlePercent());
            case FBWB ->Lang.tr("hud.terminal.status.fbwb", Math.floorMod((int) Math.round(Math.toDegrees(holdYaw)), 360),
                    (int) Math.round(holdAlt));
            case LAND -> landRouteLeft < 0.0 ? Component.empty() : Lang.tr("hud.terminal.status.dist", (int) landRouteLeft);
            case TAKEOFF -> tkPhase == 0 ? Lang.tr("hud.terminal.status.roll", (int) st.speed)
                    : Lang.tr("hud.terminal.status.climb", (int) (st.posY - tkStartAlt), (int) (Double.isNaN(tkPlanAlt)
                            ? Math.max(8.0, in.takeoffClimb()) : Math.max(tkPlanAlt - tkStartAlt, 8.0)));
            case AUTOTUNE -> tuneStage();
            default -> Component.empty();
        };
    }

    private Component tuneStage() {
        if (!(phase.getContents() instanceof TranslatableContents label)) {
            return Component.empty();
        }
        String key = label.getKey();
        return switch (key.substring(key.lastIndexOf('.') + 1)) {
            case "verify" -> Lang.tr("hud.terminal.tune.verify");
            case "polarity_travel" -> Lang.tr("hud.terminal.tune.polarity");
            case "ff" -> Lang.tr("hud.terminal.tune.ff");
            case "pid" -> Lang.tr("hud.terminal.tune.pid");
            case "accel" -> Lang.tr("hud.terminal.tune.vmax");
            case "stall" -> Lang.tr("hud.terminal.tune.vmin");
            case "climb_sweep", "climb_confirm", "stall_climb", "tune_climb_in" -> Lang.tr("hud.terminal.tune.climb");
            case "trim" -> Lang.tr("hud.terminal.tune.trim");
            case "alt_settle", "alt_step" -> Lang.tr("hud.terminal.tune.altitude");
            case "bank_settle", "bank_hold" -> Lang.tr("hud.terminal.tune.bank");
            case "turn" -> Lang.tr("hud.terminal.tune.turn");
            case "gyro" -> Lang.tr("hud.terminal.tune.gyro");
            case "pitch_step_settle", "pitch_step", "pitch_step_back" -> Lang.tr("hud.terminal.tune.pitch");
            case "yaw_check" -> Lang.tr("hud.terminal.tune.yaw");
            case "settle", "settle_before" -> Lang.tr("hud.terminal.tune.settle");
            default -> Component.empty();
        };
    }

    private void gyroSignals(FlightInput in, ApMode mode) {
        int gyroMode = in.gyroMode();
        if (gyroMode == FlightInput.GYRO_NONE) {
            gyroRollSig = 15;
            gyroPitchSig = 15;
            return;
        }
        int rollStatic = clampSignal(in.gyroRollStatic());
        int pitchStatic = clampSignal(in.gyroPitchStatic());
        boolean rollDynamic = gyroMode == FlightInput.GYRO_DYNAMIC;
        boolean pitchDynamic = gyroMode == FlightInput.GYRO_DYNAMIC
                || gyroMode == FlightInput.GYRO_DYN_PITCH;

        int roll = rollDynamic ? (int) Math.rint(gains.gyroRollAuto) : rollStatic;
        int pitch = pitchDynamic ? (int) Math.rint(gains.gyroPitchAuto) : pitchStatic;

        if (mode == ApMode.AUTOTUNE && !tuneVerifyActive) {
            if (rollDynamic) {
                roll = tuneGyroRoll >= 0 ? clampSignal(tuneGyroRoll) : rollStatic;
            }
            if (pitchDynamic) {
                pitch = tuneGyroPitch >= 0 ? clampSignal(tuneGyroPitch) : pitchStatic;
            }
        } else if (mode == ApMode.RECOVER) {
            if (rollDynamic) {
                roll = Math.min(roll, 4);
            }
            if (pitchDynamic) {
                pitch = Math.min(pitch, 4);
            }
        } else {
            boolean terminal = terminalPhase || strikeDive;
            // flown at the stiffness it was identified at and only the terminal phase frees the axis
            if (rollDynamic) {
                roll = terminal ? 15 : roll;
            }
            if (pitchDynamic) {
                pitch = terminal ? 15 : pitch;
            }
        }
        gyroRollSig = clampSignal(roll);
        gyroPitchSig = clampSignal(pitch);
    }

    private static int clampSignal(int signal) {
        return Math.max(0, Math.min(15, signal));
    }

    private void enterMode(ApMode mode, FlightInput in) {
        // between flying modes the integrators keep the trim
        boolean carry = airborne && lastMode != null && lastMode != ApMode.OFF && mode != ApMode.OFF;
        if (!carry) {
            springState = Double.NaN;
            rollPid.reset();
            pitchPid.reset(airborne ? gains.elevTrim : 0.0);
            balanceOn = false;
            yawPid.reset();
            lastPDem = 0;
            lastQDem = 0;
            lastRDem = 0;
        }
        throttleInt = 0;
        pitchInt = 0;
        lastSpeed = Double.NaN;
        holdYaw = st.yaw;
        holdAlt = st.posY;
        throttleFloorOn = false;
        tecsHgtLtd = Double.NaN;
        recoverGround = 0;
        tuneOverrideMask = 0;
        if (mode != ApMode.TAKEOFF && mode != ApMode.AUTO && mode != ApMode.RECOVER) {
            tkResumeWp = -1;
            tkPlanAlt = Double.NaN;
        }
        if (mode != ApMode.TAKEOFF && mode != ApMode.RECOVER) {
            tkGuided = false;
        }
        if (mode != ApMode.LOITER && mode != ApMode.RECOVER) {
            loiterGiven = false;
        }
        switch (mode) {
            case AUTO -> {
                hasPrevWp = false;
                strikeDive = false;
                strikeReattack = false;
                strikeEmergency = false;
                strikeCruiseAlt = Double.NaN;
                strikeBestDist = Double.MAX_VALUE;
                strikeMinGamma = 0;
                dropFired = false;
                attackEngaged = false;
                loiterActive = false;
                loiterDir = 0;
                var wps = in.waypoints();
                boolean resumed = tkResumeWp >= 0;
                if (!resumed) {
                    rowsLeg = -1;
                }
                if (!wps.isEmpty()) {
                    if (resumed) {
                        wpIndex = Math.min(tkResumeWp, wps.size() - 1);
                        forceFirstWp = false;
                    } else if (lastMode == ApMode.RECOVER && recoverReturn == ApMode.AUTO && wpIndex < wps.size()) {
                        rowsLeg = wpIndex;
                        rowsDone = Integer.MAX_VALUE;
                    } else if (forceFirstWp || onGround()) {
                        wpIndex = 0;
                        forceFirstWp = false;
                    } else {
                        int best = 0;
                        double bestD = Double.MAX_VALUE;
                        for (int i = 0; i < wps.size(); i++) {
                            double dx = wps.get(i).x() - st.posX;
                            double dz = wps.get(i).z() - st.posZ;
                            double d = dx * dx + dz * dz;
                            if (d < bestD) {
                                bestD = d;
                                best = i;
                            }
                        }
                        wpIndex = best;
                        rowsLeg = best;
                        rowsDone = Integer.MAX_VALUE;
                    }
                }
                tkResumeWp = -1;
                tkPlanAlt = Double.NaN;
            }
            case TAKEOFF -> {
                forceFirstWp = true;
                tkPhase = 0;
                tkTicks = 0;
                tkYaw = st.yaw;
                tkStartAlt = st.posY;
                tkGroundPitch = st.pitch;
                tkBlind = st.law.square() && !lift.known();
                tkStalled = false;
                if (st.speed < 3.0 && st.groundSpeed < 3.0) {
                    standTicks = 100;                  // standing at the takeoff so the stand height is taken at once
                    standGuessTicks = 100;
                    watchStand(in);
                }
            }
            case LOITER -> {
                if (!loiterGiven) {
                    // centre one radius abeam so the aircraft starts on the circle flying along it
                    double radius = FlightState.clamp(in.loiterRadius(), 40.0, 1000.0);
                    loiterCx = st.posX + radius * Math.cos(st.yaw);
                    loiterCz = st.posZ + radius * Math.sin(st.yaw);
                    loiterAlt = st.posY;
                    loiterDir = 1;
                }
            }
            case GUIDED -> {
                guidedLeg = null;
                forceFirstWp = false;
                strikeDive = false;
            }
            case LAND -> {
                boolean resumeFinal = lastMode == ApMode.RECOVER && recoverReturn == ApMode.LAND
                        && !in.allowGoAround() && landPhase == 1;
                if (!resumeFinal) {
                    landPhase = 0;
                    landPlanned = false;
                    landFinal = Double.NaN;
                }
                landHDem = Double.NaN;
            }
            case AUTOTUNE -> {
                if (tuneResuming) {
                    tuneResuming = false;
                    holdAlt = tuneBaseAlt;
                    tuneClimbIn = st.posY < tuneBaseAlt - 10.0;
                } else {
                    tune.reset();
                    tune.setTurnBank(Math.toRadians(30.0));
                    tuneBankFree = true;
                    tuneRatesSet = false;
                    tuneEnvelopeSet = false;
                    envStep = 0;
                    wingTick = 0;
                    envTick = 0;
                    stirTick = 0;
                    stirRound = 0;
                    tuneDeadAxis = 0;
                    rudRollSum = 0.0;
                    rudYawSum = 0.0;
                    rudSqSum = 0.0;
                    rudSideSum = 0.0;
                    rudSideSq = 0.0;
                    stirTrackWas = Double.NaN;
                    stirPWas = Double.NaN;
                    java.util.Arrays.fill(rudLine, 0.0);
                    lastTunePhase = -1;
                    verifyEpoch = -1;
                    routeFrozen = false;
                    routeStep = 0.0;
                    if (in.verifyOnly()) {
                        tune.beginVerifyOnly();
                    }
                    tuneVerifyRequested = in.verifyOnly();
                    double floorNow = Double.isNaN(curFloor) ? st.posY - TUNE_BLIND_FLOOR : curFloor;
                    double wanted = in.tuneAlt() > 1.0 ? in.tuneAlt() : st.posY;
                    tuneBaseAlt = Math.max(wanted, floorNow + TUNE_MARGIN);
                    tuneClimbIn = st.posY < tuneBaseAlt - 10.0;
                    holdAlt = tuneBaseAlt;
                    tuneRecoveries = 0;
                    tuneExpectsSlow = false;
                    protTripped = false;
                    tuneVSeen = 0.0;
                    if (in.limits() != null) {
                        gains.deflRoll = Math.toDegrees(in.limits().maxRollDeflection());
                        gains.deflPitch = Math.toDegrees(in.limits().maxPitchDeflection());
                        gains.deflYaw = Math.toDegrees(in.limits().maxYawDeflection());
                        gains.sanitize();
                    }
                }
            }
            case RECOVER -> recoverStable = 0;
            case FBWA -> {
                fbwaThrottle = lastMode != ApMode.OFF ? lastThrottleOut : onGround() ? 0.0 : gains.trimThrottle;
                fbwaRollStick = 0.0;
                fbwaPitchStick = 0.0;
            }
            case FBWB -> {
                fbwbHdgCapture = true;
                fbwbHdgTicks = 0;
                fbwbAltCapture = Math.abs(st.climbRate) > FBWB_CAPTURE_VS;
                fbwbAltTicks = 0;
            }
            default -> { }
        }
    }

    private static final class Surfaces {
        double aileron, elevator, rudder, throttle;
        double dist;
        ApMode newMode;
    }

    private Surfaces neutralSurfaces() {
        phase = Component.empty();
        return new Surfaces();
    }

    private boolean onGround() {
        return st.speed < 3.0 && st.groundSpeed < 3.0 && Math.abs(st.climbRate) < 0.5;
    }

    // the cruise of an airframe nobody has measured
    private static final double CRUISE_AOA = Math.toRadians(5.0), CRUISE_AOA_BAND = Math.toRadians(1.5),
            CRUISE_AOA_SLOW = Math.toRadians(9.0);
    private static final double CRUISE_THR_HIGH = 0.8;
    // g in hand at the cruise for a 35 degree bank
    private static final double CRUISE_LIFT_ROOM = 1.22;
    private static final double CRUISE_LIFT_ROOM_SQUARE = 1.4;

    private double liftRoom() {
        return st.law.square() ? CRUISE_LIFT_ROOM_SQUARE : CRUISE_LIFT_ROOM;
    }
    private int steadyTicks;
    private double steadyThr, steadyAoa, steadyPitch;

    private void provisionalEnvelope(FlightInput in) {
        if (gains.envPress > 0.05 && Math.abs(gains.envPress - pressSlow) > 0.003) {
            gains.cruise *= st.law.speedForPressure(pressSlow / gains.envPress);
        }
        gains.envPress = pressSlow;
        gains.vMaxAuth = false;
        // the wing's speeds come in this moment's air so first taken to pressSlow or they thin twice
        double ref = pressSlow > 0.05 ? st.law.speedForPressure(pressSlow / st.pressure) : 1.0;
        double slow = slowestNow() * ref;
        double fast = fastestNow() * ref;
        double base;
        if (in.cruiseOverride() > 1.0) {
            base = in.cruiseOverride();
        } else {
            if (!gains.cruiseSeen && !Double.isNaN(slow)) {
                double middle = 0.5 * (incidenceLimit() + CRUISE_AOA);
                double easy = ref * Math.min(lift.speedFor(st.pressure, middle, G), 400.0);
                double roomy = st.law.square() ? ref * Math.min(speedCarrying(liftRoom() * G), 400.0) : CRUISE_LIFT_ROOM * slow;
                double least = slow * st.law.speedForLoad(1.1);
                gains.cruise = FlightState.clamp(Math.max(roomy, easy), least, Math.max(least, 0.85 * fast));
                gains.cruiseSeen = true;
                gainsDirty = true;
            } else if (!gains.cruiseSeen && airborne && st.speed > 5.0 && in.mode() != ApMode.OFF) {
                gains.cruise = st.speed * ref;
                gains.cruiseSeen = true;
                gainsDirty = true;
            }
            if (gains.cruiseSeen && !Double.isNaN(slow) && gains.cruise < slow * st.law.speedForLoad(1.12)) {
                gains.cruise = slow * st.law.speedForLoad(1.12);
            }
            if (gains.cruiseSeen && st.law.square() && airborne) {
                double carries = carrySpeed(false) * ref;
                if (!Double.isNaN(carries) && gains.cruise < 1.03 * carries) {
                    gains.cruise = Math.min(gains.cruise + 1.0 * DT, 1.03 * carries);
                }
            }
            base = gains.cruise;
        }
        if (gains.trimPitch == FlightGains.DEFAULT_TRIM_PITCH && lift.known() && airborne && gains.cruiseSeen
                && in.mode() != ApMode.OFF && in.mode() != ApMode.TAKEOFF && in.mode() != ApMode.RECOVER
                && Math.abs(st.speed * ref - gains.cruise) < 0.1 * gains.cruise
                && Math.abs(st.climbRate) < 0.05 * st.speed) {
            double most = st.law.square() ? 0.26 : 0.30;
            gains.trimPitch = FlightState.clamp(lift.incidenceFor(pressSlow, gains.cruise, G), st.law.square() ? -0.20 : -0.30, most);
            gainsDirty = true;
        }
        gains.vMin = Double.isNaN(slow) ? 0.7 * base : FlightState.clamp(slow, 0.4 * base, (st.law.square() ? 0.92 : 0.85) * base);
        // the fastest the elevator holds is an edge so the limit stands inside it
        gains.vMax = Math.min(1.6 * base, Math.max(1.15 * base, 0.88 * fast));
    }

    // Learns the elevator trim of every airframe and walks only an unmeasured cruise
    private void adaptCruise(FlightInput in, ApMode mode, double throttle, boolean walk) {
        boolean flown = mode == ApMode.FBWB || mode == ApMode.AUTO || mode == ApMode.LOITER || mode == ApMode.GUIDED;
        boolean steady = flown && airborne && !Double.isNaN(telHDem) && !terminalPhase
                && Math.abs(st.roll) < Math.toRadians(8.0) && Math.abs(st.climbRate) < 0.8
                && Math.abs(filteredVdot) < 0.3;
        boolean onSpeed = Math.abs(st.speed - cruise) < 0.08 * cruise;
        if (!steady) {
            steadyTicks = 0;
            return;
        }
        if (steadyTicks++ == 0) {
            steadyThr = throttle;
            steadyAoa = st.aoa;
            steadyPitch = st.pitch;
        } else {
            steadyThr += (throttle - steadyThr) * 0.05;
            steadyAoa += (st.aoa - steadyAoa) * 0.05;
            steadyPitch += (st.pitch - steadyPitch) * 0.05;
        }
        if (steadyTicks < 60) {
            return;
        }
        steadyTicks = 0;
        if (Math.abs(elevBase - gains.elevTrim) > 0.05) {
            gains.elevTrim += (elevBase - gains.elevTrim) * 0.5;
            gainsDirty = true;
        }
        double cost = incidenceCost();
        double zero = cost > 0.5 && !st.law.square() ? aoaBase - elevBase / cost : Double.NaN;
        if (!Double.isNaN(zero) && (Double.isNaN(gains.aoaZero) || Math.abs(zero - gains.aoaZero) > Math.toRadians(0.7))) {
            gains.aoaZero = Double.isNaN(gains.aoaZero) ? zero : gains.aoaZero + (zero - gains.aoaZero) * 0.5;
            gainsDirty = true;
        }
        if (!walk || !onSpeed) {
            return;
        }
        // trim throttle and attitude noted even while the cruise still walks
        if (Math.abs(steadyThr - gains.trimThrottle) > 0.03 || Math.abs(steadyPitch - gains.trimPitch) > 0.01) {
            gains.trimThrottle += (steadyThr - gains.trimThrottle) * 0.5;
            gains.trimPitch += (steadyPitch - gains.trimPitch) * 0.5;
            gains.sanitize();
            gainsDirty = true;
        }
        int step = 0;
        // over nine degrees is the slow end only for a wing with little lift left there
        double pvNow = st.pressure * st.speed;
        double room = lift.known() ? lift.force(st.pressure, st.speed, incidenceLimit()) / G : Double.NaN;
        boolean slowEnd = steadyAoa > CRUISE_AOA_SLOW && (Double.isNaN(room) || room < 1.35);
        if (slowEnd) {
            step = 1;
        } else if (steadyThr > CRUISE_THR_HIGH) {
            boolean roomSlower = Double.isNaN(room) ? steadyAoa < CRUISE_AOA_SLOW * 0.93
                    : lift.force(st.pressure, 0.95 * st.speed, incidenceLimit()) > liftRoom() * 1.05 * G;
            if (roomSlower) {
                step = -1;
            }
        } else if (lift.known() && lift.force(st.pressure, st.speed, incidenceLimit()) < liftRoom() * G) {
            if (steadyThr < CRUISE_THR_HIGH - 0.1 && elevBase > -0.6) {
                step = 1;
            }
        } else if (steadyAoa > CRUISE_AOA + CRUISE_AOA_BAND && steadyThr < CRUISE_THR_HIGH - 0.1) {
            step = 1;
        } else if (steadyAoa < CRUISE_AOA - CRUISE_AOA_BAND
                && (!lift.known() || lift.force(st.pressure, 0.95 * st.speed, incidenceLimit()) > liftRoom() * 1.1 * G) && elevBase < BOOST_OFF - 0.1
                && pitchCapUp > st.pitch + Math.toRadians(4.0)) {
            step = -1;
        }
        if (in.cruiseOverride() > 1.0) {
            step = 0;
        }
        cruiseSettled = step == 0 ? cruiseSettled + 1 : 0;
        if (step != 0) {
            gains.cruise = FlightState.clamp(Math.min(gains.cruise, st.speed) * (1.0 + 0.05 * step), 4.0, 200.0);
            gainsDirty = true;
        }
    }

    private void applyGroundCheck(AxisCheck check) {
        String[] mark = new String[3];
        for (int axis = 0; axis < 3; axis++) {
            double sign = check.sign()[axis];
            if (sign == 0.0) {
                mark[axis] = "?";
                continue;
            }
            mark[axis] = sign > 0.0 ? "+" : "-";
            if (check.crossed()[axis]) {
                tune.note(Lang.tr("tune.check.crossed", axis + 1));
            }
            double had = axis == 0 ? gains.rollSign : axis == 1 ? gains.pitchSign : gains.yawSign;
            if (gains.tunedRates) {
                if (sign != had) {
                    tune.note(Lang.tr("tune.check.differs", axis + 1));
                }
                continue;
            }
            double power = check.power()[axis];
            if (st.law.square() && check.share() > 0.0) {
                // the check read power per unit of travel and the loops ask per unit of effect
                double told = axis == 1
                        ? Math.abs(SurfaceLaw.singleEffect(st.law, check.probeSpeed(), check.probeIncidence(), elevTravel,
                                check.trimLayout(), check.share() * sign)
                                - SurfaceLaw.singleEffect(st.law, check.probeSpeed(), check.probeIncidence(), elevTravel,
                                        check.trimLayout(), 0.0))
                        : axis == 0 ? Math.abs(SurfaceLaw.pairEffect(st.law, check.probeSpeed(), check.probeIncidence(), ailTravel, check.share()))
                        : check.share();
                if (told > 1.0E-3) {
                    power *= check.share() / told;
                }
            }
            double damping = check.damping()[axis];
            gains.idGeom |= 1 << axis;
            geomDoubt[axis] = 0;
            identDelay[axis] = 3.0;
            identSaved[axis] = power;
            if (axis == 0) {
                gains.rollSign = sign;
                gains.rollIdB = power;
                gains.rollIdA = damping;
                identRoll.reset();
                identRoll.seed(power, damping);
                if (sign != had) {
                    rollPid.reset();
                }
            } else if (axis == 1) {
                gains.pitchSign = sign;
                gains.pitchIdB = power;
                gains.pitchIdA = damping;
                gains.pitchIdM = check.pitchM();
                gains.aoaZero = Double.isFinite(check.trimAoa()) ? FlightState.clamp(check.trimAoa(), -0.5, 0.5) : Double.NaN;
                identPitch.reset();
                identPitch.seed(power, damping, check.pitchM());
                if (sign != had) {
                    pitchPid.reset();
                }
            } else {
                gains.yawSign = sign;
                gains.yawIdB = power;
                gains.yawIdA = damping;
                identYaw.reset();
                identYaw.seed(power, damping);
                if (sign != had) {
                    yawPid.reset();
                }
            }
        }
        if (!gains.tunedRates && Double.isFinite(check.rudRoll())) {
            gains.rudRoll = check.rudRoll();
            gainsDirty = true;
        }
        // the elevator balance from the sails is taken even on a tuned airframe
        if (Double.isFinite(check.trimA()) && Double.isFinite(check.trimB())) {
            trimId.seed(check.trimA(), check.trimB(), check.trimLayout(), st.law.kind(), true);
            if (trimId.known()) {
                gains.trimA = trimId.a();
                gains.trimB = trimId.b();
                gains.trimLayout = trimId.layout();
                trimSavedA = trimId.a();
                trimSavedB = trimId.b();
            }
        }
        if (!lift.known() && check.liftC1() + check.liftC2() > 0.0) {
            lift.seed(check.liftC0(), check.liftC1(), check.liftC2(), st.law.kind());
            if (lift.known()) {
                gains.liftC0 = lift.c0();
                gains.liftC1 = lift.c1();
                gains.liftC2 = lift.c2();
                liftSaved = liftMark();
            }
        }
        gainsDirty = true;
        tune.note(Lang.tr("tune.check.result", mark[0], mark[1], mark[2]));
    }

    // rad/s
    private static final double RATE_CROSSOVER = 2.5;
    // a fit in flight reads power and damping about a fifth low
    private static final double IDENT_BIAS = 1.25;

    private double identBias(int axis) {
        return (gains.idGeom & (1 << axis)) != 0 ? 1.0 : IDENT_BIAS;
    }
    // ticks
    private final double[] identDelay = {3.0, 3.0, 3.0};
    private final double[] identSaved = new double[3];
    private final int[] geomDoubt = new int[3];

    private double[] identifiedGains(int axis, double pv) {
        double stored = axis == 0 ? gains.rollIdB : axis == 1 ? gains.pitchIdB : gains.yawIdB;
        double bias = identBias(axis);
        double power = Math.abs(stored) * pv * bias;
        if (!(power > 1.0E-4)) {
            return null;
        }
        double damping = (axis == 0 ? gains.rollIdA : axis == 1 ? gains.pitchIdA : gains.yawIdA) * dampP() * bias;
        double crossover = FlightState.clamp(0.42 / (identDelay[axis] * DT + 0.04), 1.0, RATE_CROSSOVER);
        double p = FlightState.clamp(Math.max(crossover - damping, 0.35 * crossover) / power, 0.02, 8.0);
        if (st.law.square()) {
            // lift fix damping goes with the sails' incidence so P closes the loop alone
            p = FlightState.clamp(crossover / power, 0.02, 8.0);
        }
        double ff = FlightState.clamp(damping / power, 0.0, 12.0);
        double i = p * FlightState.clamp(damping, 0.6, 3.0);
        return new double[] {ff, p, i, p * 0.03};
    }

    private void absorb(int axis, AxisIdent ident, ApMode mode) {
        if (!ident.known()) {
            return;
        }
        double power = ident.powerPerPv();
        double stored = axis == 0 ? gains.rollIdB : axis == 1 ? gains.pitchIdB : gains.yawIdB;
        double storedA = axis == 0 ? gains.rollIdA : axis == 1 ? gains.pitchIdA : gains.yawIdA;
        if ((gains.idGeom & (1 << axis)) != 0 && stored != 0.0) {
            // ground check figures stand unless flight reads the other sign for two seconds
            if (stored * power < 0.0) {
                if (++geomDoubt[axis] <= 40) {
                    return;
                }
                gains.idGeom &= ~(1 << axis);
            } else {
                geomDoubt[axis] = 0;
                return;
            }
        }
        if (stored == 0.0 || stored * power < 0.0) {
            stored = power;
            storedA = ident.damping();
            identDelay[axis] = ident.delayTicks();
            if (axis == 1) {
                gains.pitchIdM = ident.coupling();
            }
        } else {
            stored += (power - stored) * 0.03;
            storedA += (ident.damping() - storedA) * 0.03;
            identDelay[axis] += (ident.delayTicks() - identDelay[axis]) * 0.03;
            if (axis == 1) {
                gains.pitchIdM += (ident.coupling() - gains.pitchIdM) * 0.03;
            }
        }
        if (axis == 0) {
            gains.rollIdB = stored;
            gains.rollIdA = storedA;
        } else if (axis == 1) {
            gains.pitchIdB = stored;
            gains.pitchIdA = storedA;
        } else {
            // yaw only stored for the tune since ordinary flight hardly moves a rudder
            gains.yawIdB = stored;
            gains.yawIdA = storedA;
            double yawSign = Math.signum(stored);
            if (yawSign != 0.0 && yawSign != gains.yawSign) {
                gains.yawSign = yawSign;
                yawPid.reset();
                polarityFound(2, yawSign);
            }
            return;
        }
        double sign = Math.signum(stored);
        if ((mode != ApMode.AUTOTUNE || !tuneRatesSet) && sign != 0.0) {
            if (axis == 0 && sign != gains.rollSign) {
                gains.rollSign = sign;
                rollPid.reset();
                polarityFound(0, sign);
            } else if (axis == 1 && sign != gains.pitchSign) {
                gains.pitchSign = sign;
                pitchPid.reset();
                polarityFound(1, sign);
            }
        }
        if (changed(identSaved[axis], stored)) {
            identSaved[axis] = stored;
            gainsDirty = true;
        }
    }

    // travel per attempt and ticks
    private static final double[] PROBE_STEP = {0.12, 0.25, 0.45, 0.8};
    private static final int PROBE_HALF = 5, PROBE_REST = 14;

    // Stirs roll and pitch too on an untuned airframe
    private void identify(FlightInput in, ApMode mode, Surfaces out) {
        boolean flying = mode != ApMode.OFF && airborne && st.snapFresh && st.speed > 5.0 && Math.abs(st.aoa) < Math.toRadians(35)
                && !(mode == ApMode.TAKEOFF && tkPhase == 0) && !(mode == ApMode.LAND && landPhase >= 2);
        boolean calm = Math.abs(st.roll) < Math.toRadians(30) && Math.abs(st.pitch) < Math.toRadians(30);
        boolean mayProbe = flying && calm && !gains.tunedRates && mode != ApMode.AUTOTUNE && mode != ApMode.RECOVER
                && mode != ApMode.LAND && !(mode == ApMode.TAKEOFF && st.posY - tkStartAlt < 6.0);
        if (probeAxis < 0 && mayProbe && --probeWait < 0) {
            for (int k = 0; k < 2; k++) {
                int axis = (probeTries[0] < probeTries[1] ? 0 : 1) ^ k;
                AxisIdent ident = axis == 0 ? identRoll : identPitch;
                double have = axis == 0 ? gains.rollIdB : gains.pitchIdB;
                if (have == 0.0 && !ident.known() && probeTries[axis] < PROBE_STEP.length) {
                    probeAxis = axis;
                    probeTick = 0;
                    break;
                }
            }
        }
        if (probeAxis >= 0) {
            if (!mayProbe) {
                probeAxis = -1;
            } else {
                double step = PROBE_STEP[probeTries[probeAxis]];
                double offset = probeTick < PROBE_HALF ? step : probeTick < 2 * PROBE_HALF ? -step : 0.0;
                if (probeAxis == 0) {
                    out.aileron = FlightState.clamp(out.aileron + offset, -1.0, 1.0);
                } else {
                    out.elevator = FlightState.clamp(out.elevator + offset, -1.0, 1.0);
                }
                if (++probeTick >= 2 * PROBE_HALF + PROBE_REST) {
                    probeTries[probeAxis]++;
                    probeAxis = -1;
                    probeWait = 6;
                }
            }
        }
        double pv = controlPv();
        double ailTold = out.aileron, elevTold = out.elevator, rudTold = out.rudder;
        if (shaped()) {
            ailTold = SurfaceLaw.pairEffect(st.law, st.speed, shapeIncidence(), ailTravel, out.aileron);
            elevTold = gains.pitchSign * SurfaceLaw.singleEffect(st.law, st.speed, shapeIncidence(), elevTravel, trimId.layout(),
                    out.elevator * gains.pitchSign);
        }
        identRoll.update(ailTold, pv, dampP(), st.p, st.sideslip, flying);
        identPitch.update(elevTold, pv, dampP(), st.q, st.aoa, flying);
        identYaw.update(rudTold, pv, dampP(), st.r, st.sideslip, flying);
        absorb(0, identRoll, mode);
        absorb(1, identPitch, mode);
        if (mode == ApMode.AUTOTUNE && !tuneRatesSet) {
            absorb(2, identYaw, mode);
        }
    }

    private void polarityFound(int axis, double sign) {
        gainsDirty = true;
        tune.note(Lang.tr("tune.ident.sign", axis + 1, Lang.num("%+.0f", sign)));
    }

    private static boolean changed(double stored, double now) {
        return stored == 0.0 || stored * now < 0.0 || Math.abs(now - stored) > 0.2 * Math.abs(stored);
    }

    private void cascade(Surfaces out, double rollCmd, double pitchCmd, boolean integrate) {
        if (!terminalPhase && !strikeDive && !bankLimitOff && !Double.isNaN(telHDem)) {
            double deficit = telHDem - st.posY;
            bankCutTicks = deficit > 12.0 && st.climbRate < lastHdotDem - 1.0 ? bankCutTicks + 1 : 0;
            if (deficit > 12.0 && st.climbRate < lastHdotDem - 1.0) {
                double allow = bankAllowance(deficit);
                if (Math.abs(rollCmd) > allow) {
                    protTripped = true;
                }
                rollCmd = FlightState.clamp(rollCmd, -allow, allow);
            }
        }
        if (airborne && bankLimitOff && !terminalPhase && !strikeDive) {
            // a test with the limits off still gets only the bank the ailerons can take off and hold
            double room = lateralRoom();
            rollCmd = FlightState.clamp(rollCmd, -room, room);
        }
        if (airborne && !terminalPhase && !strikeDive && !bankLimitOff) {
            double room = bankRoom();
            roomPlan = Double.isNaN(roomPlan) ? room : Math.min(room, roomPlan + PLAN_RISE * DT);
            double open = bankRoom(BANK_OPEN);
            roomPlanOpen = Double.isNaN(roomPlanOpen) ? open : Math.min(open, roomPlanOpen + PLAN_RISE * DT);
            if (Math.abs(st.roll) < Math.toRadians(6.0) && Math.abs(rollCmd) < Math.toRadians(6.0)) {
                roomLevel = Double.isNaN(roomLevel) ? roomPlan : roomLevel + (roomPlan - roomLevel) * 0.05;
            }
            if (Math.abs(rollCmd) > room + Math.toRadians(2.0)) {
                protTripped = true;
            }
            rollCmd = FlightState.clamp(rollCmd, -room, room);
            pitchAsked = pitchCmd;
            pitchCmd = FlightState.clamp(pitchCmd, pitchCapDown, pitchCapUp);
        } else {
            pitchAsked = pitchCmd;
        }
        telRollCmd = rollCmd;
        telPitchCmd = pitchCmd;
        double limitScale = terminalPhase ? 1.8 : 1.0;
        // nose up in a turn the bank grows by itself so roll against it at that rate
        double rollKin = terminalPhase ? 0.0 : FlightState.clamp(
                -(st.q * Math.sin(st.roll) + st.r * Math.cos(st.roll)) * Math.tan(FlightState.clamp(st.pitch, -1.0, 1.0)),
                -Math.toRadians(12.0), Math.toRadians(12.0));
        double pRaw = FlightState.clamp(FlightState.wrapAngle(rollCmd - st.roll) * gains.attPRoll + rollKin,
                -rollRateLimit * limitScale, rollRateLimit * limitScale);
        double against = -lastAil * gains.rollSign * Math.signum(st.roll);
        double lead = FlightState.clamp((against - 0.6) / 0.3, 0.0, 1.0);
        if (st.law.square() && st.p * Math.signum(st.roll) < -Math.toRadians(3.0)) {
            // lift fix a bank coming off at more than 3 deg/s is not being lost
            lead = 0.0;
        }
        double wanted = FlightState.clamp(st.roll, Math.min(rollCmd, 0.0) - Math.toRadians(3.0),
                Math.max(rollCmd, 0.0) + Math.toRadians(3.0));
        double yawBank = st.roll + lead * (wanted - st.roll);
        if (lead > 0.5 && Math.abs(st.roll) > Math.abs(wanted) + Math.toRadians(10.0) && !terminalPhase) {
            pitchCmd = Math.min(pitchCmd, Math.max(levelTrim(), 0.0) + Math.toRadians(2.0));
        }
        double turnRate = st.speed > 4.0
                ? G * Math.tan(FlightState.clamp(yawBank, -1.2, 1.2)) / st.speed
                : 0.0;
        // the nose stands still at q = r tan bank with the yaw flown not the settled turn formula
        double qFf = terminalPhase ? 0.0
                : FlightState.clamp(st.r * Math.tan(FlightState.clamp(st.roll, -1.05, 1.05)), 0.0, PITCH_RATE_MAX);
        double rFf = turnRate * Math.cos(st.roll) * Math.cos(st.pitch);
        double qRaw = FlightState.clamp((pitchCmd - st.pitch) * gains.attPPitch,
                -pitchRateLimit * limitScale, pitchRateLimit * limitScale) + qFf;
        // top rudder against the bank past the one wanted and its slip left to roll the wings back
        double rRaw = rFf + SIDESLIP_GAIN * st.sideslip * (1.0 - lead) - lead * TOP_RUDDER * (st.roll - wanted);
        if (st.law.square()) {
            // lift fix no top rudder since a slip rolls nothing there
            rRaw = rFf + SIDESLIP_GAIN * st.sideslip;
        }

        double pDem = slewTo(lastPDem, pRaw, ROLL_ACC_MAX * DT * limitScale);
        double qDem = slewTo(lastQDem, qRaw, PITCH_ACC_MAX * DT * limitScale);
        double rDem = slewTo(lastRDem, rRaw, YAW_ACC_MAX * DT * limitScale);
        lastPDem = pDem;
        lastQDem = qDem;
        lastRDem = rDem;

        double aileron = rollPid.update(pDem, st.p, DT, integrate && !overridden(0));
        if (shaped()) {
            aileron = SurfaceLaw.pairTravel(st.law, st.speed, shapeIncidence(), ailTravel, aileron);
        }
        out.aileron = lastAil = slewTo(lastAil, aileron, SURFACE_SLEW * limitScale);
        double follow = lift.known() ? FlightState.clamp(pathLag(), 0.3, 4.0) : 1.0;
        double springCmd = pitchCmd - bankPitchNow;
        if (!airborne || Double.isNaN(springState)) {
            springState = springCmd;
        }
        springState += (springCmd - springState) * Math.min(1.0, DT / follow);
        double spring = FlightState.clamp(SPRING_SHARE * incidenceCost() * (springCmd - springState), -0.7, 0.7);
        double bankHold = FlightState.clamp(SPRING_SHARE * Math.min(incidenceCost(), BANK_HOLD_COST) * bankAlphaNow, 0.0, 0.6);
        double balance = 0.0;
        boolean balanced = st.law.square() && trimId.ready() && airborne && st.speed > 4.0;
        if (balanced) {
            double path = Math.asin(FlightState.clamp(st.climbRate / st.speed, -0.7, 0.7));
            double cosBank = Math.max(Math.cos(st.roll), 0.6);
            double asked = FlightState.clamp((pitchCmd - path) / cosBank,
                    squareTrim() ? incidenceFloor() - Math.toRadians(2.0) : Math.toRadians(-14.0),
                    squareTrim() ? incidenceLimit() + Math.toRadians(2.0) : Math.toRadians(16.0));
            if (Double.isNaN(balanceAsked) || !balanceOn) {
                balanceAsked = asked;
            }
            balanceAsked += (asked - balanceAsked) * Math.min(1.0, DT / BALANCE_LAG);
            balance = FlightState.clamp(trimId.elevatorFor(st.speed, balanceAsked, elevTravel), -1.0, 1.0);
            spring = 0.0;
            bankHold = 0.0;
        }
        if (balanced != balanceOn) {
            // the integrator's share goes to the balance and back so the surface does not jump
            double had = pitchPid.held();
            if (balanced) {
                pitchPid.shift(-Math.signum(balance) * Math.min(Math.abs(balance), Math.max(0.0, had * Math.signum(balance))));
            } else {
                pitchPid.shift(balanceWas);
            }
            balanceOn = balanced;
        }
        balanceWas = balance;
        double elevator;
        if (shaped()) {
            double held = FlightState.clamp(spring + bankHold + balance, -1.0, 1.0);
            double stands = SurfaceLaw.singleEffect(st.law, st.speed, shapeIncidence(), elevTravel, trimId.layout(), held);
            double loop = pitchPid.update(qDem, st.q, DT, integrate && !overridden(1), stands) * gains.pitchSign;
            elevator = gains.pitchSign * SurfaceLaw.singleTravel(st.law, st.speed, shapeIncidence(), elevTravel, trimId.layout(),
                    FlightState.clamp(stands + loop, -1.0, 1.0));
        } else {
            elevator = pitchPid.update(qDem, st.q, DT, integrate && !overridden(1), balanced ? balance : 0.0);
            elevator = FlightState.clamp(elevator + gains.pitchSign * (spring + bankHold + balance), -1.0, 1.0);
        }
        out.elevator = lastElev = slewTo(lastElev, elevator, SURFACE_SLEW * limitScale);
        // rudder not shaped as its loop is a damper built round a surface weak at small travel
        if (st.law.square() && airborne) {
            // the rudder loop holds nothing in the air since it wound up on slip it could not close
            if (Double.isNaN(gains.rudRoll)) {
                yawPid.setGains(SOFT.yawFf, SOFT.yawP, 0.0, SOFT.yawD, gains.yawSign);
            } else {
                yawPid.ki = 0.0;
            }
            yawPid.shift(-yawPid.held());
        }
        double rudder = yawPid.update(rDem, st.r, DT, integrate && !overridden(2));
        if (airborne && !rudderEarned()) {
            rudder = 0.0;
            yawPid.reset();
        }
        out.rudder = lastRud = slewTo(lastRud, rudder, SURFACE_SLEW * limitScale);
        rollRateLimit = withinAuthority(rollRateLimit, ROLL_RATE_MAX, out.aileron, pDem, st.p);
        boolean full = Math.abs(out.aileron) > 0.97 && pDem * st.p >= 0.0 && Math.abs(pDem) > Math.abs(st.p) * 1.15
                && airborne && st.speed > 4.0;
        fullAilTicks = full ? fullAilTicks + 1 : 0;
        if (fullAilTicks > 10) {
            double seen = Math.abs(st.p) / st.speed;
            rollShownPerV = Double.isNaN(rollShownPerV) ? seen : rollShownPerV + (seen - rollShownPerV) * 0.1;
        }
        pitchRateLimit = withinAuthority(pitchRateLimit, PITCH_RATE_MAX, out.elevator, qDem, st.q);
        watchAuthority(pitchCmd, qFf, out.elevator);
    }

    // limits from what the surfaces can pay for
    private static final double BANK_OPEN = Math.toRadians(70.0);
    private static final double BANK_CAP_FLOOR = Math.toRadians(10.0);
    private static final double BANK_LATERAL_FLOOR = Math.toRadians(5.0);
    private static final double PITCH_OPEN = Math.toRadians(80.0);
    private static final double PINNED = 0.93, FREE = 0.78;
    // rad/s
    private static final double BANK_REOPEN = Math.toRadians(2.5);
    private static final double BANK_RESERVE = 0.85;
    // seconds
    private static final double ROLL_OUT_TIME = 2.5;
    private double bankCap = BANK_OPEN, pitchCapUp = PITCH_OPEN, pitchCapDown = -PITCH_OPEN, thrCap = 1.0;
    // m/s added while the elevator is short of nose-up travel
    private double authBoost;
    private static final double BOOST_ON = 0.72, BOOST_OFF = 0.62;
    // slow and nose up positive less the turn's share
    private double elevBase;
    private int shortUp, shortDown;
    private boolean airborne = true;
    private double groundAlt = Double.NaN;

    // share of elevator travel per radian of incidence
    private double incidenceCost() {
        if (st.law.square()) {
            return squareTrim() ? FlightState.clamp(trimId.cost(Math.max(st.speed, 4.0), aoaBase, elevTravel), 0.0, 40.0) : 0.0;
        }
        if (gains.pitchIdB == 0.0) {
            return 0.0;
        }
        // a ratio from one fit so what it reads low by cancels
        return FlightState.clamp(-gains.pitchIdM / Math.abs(gains.pitchIdB), 0.0, (gains.idGeom & 2) != 0 ? 40.0 : 20.0);
    }

    private double aoaBase;

    private double incidenceLimit() {
        return incidenceLimitAt(st.speed);
    }

    private double incidenceLimitAt(double speed) {
        double limit = gains.alphaMax - (gains.tunedSpeed ? Math.toRadians(1.0) : LIFT_MARGIN);
        if (st.law.square()) {
            if (squareTrim()) {
                limit = Math.min(limit, trimId.incidenceAt(Math.max(speed, 4.0), ELEV_REACH, elevTravel));
            }
        } else {
            double cost = incidenceCost();
            double zero = incidenceZero();
            if (cost > 0.5 && !Double.isNaN(zero)) {
                limit = Math.min(limit, zero + ELEV_REACH / cost);
            }
        }
        return airborne ? Math.max(limit, aoaBase + Math.toRadians(1.0)) : limit;
    }

    private static final double ELEV_REACH = 0.9;

    private boolean squareTrim() {
        return st.law.square() && trimId.known();
    }

    private boolean elevatorKnown() {
        return st.law.square() ? trimId.known() : incidenceCost() > 0.5 && !Double.isNaN(incidenceZero());
    }

    private double elevatorBetween(double speed, double from, double to) {
        if (st.law.square()) {
            return squareTrim() ? trimId.elevatorFor(Math.max(speed, 4.0), to, elevTravel)
                    - trimId.elevatorFor(Math.max(speed, 4.0), from, elevTravel) : 0.0;
        }
        return incidenceCost() * (to - from);
    }

    // load in m/s² and over 400 when the wing never carries it
    private double speedCarrying(double load) {
        double v = lift.speedFor(st.pressure, incidenceLimit(), load);
        if (squareTrim()) {
            for (int i = 0; i < 4 && v < 400.0; i++) {
                v = lift.speedFor(st.pressure, incidenceLimitAt(v), load);
            }
        }
        return v;
    }

    // incidence held with the elevator at neutral
    private double incidenceZero() {
        if (st.law.square()) {
            return squareTrim() ? trimId.incidenceAt(Math.max(st.speed, 4.0), 0.0, elevTravel) : Double.NaN;
        }
        // the stored figure first since the reading of the moment is wrong in a zoom
        if (!Double.isNaN(gains.aoaZero)) {
            return gains.aoaZero;
        }
        double cost = incidenceCost();
        if (airborne && cost > 0.5 && st.speed > 4.0) {
            return aoaBase - elevBase / cost;
        }
        return Double.NaN;
    }

    private double incidenceFloor() {
        if (st.law.square()) {
            return squareTrim() ? trimId.incidenceAt(Math.max(st.speed, 4.0), -ELEV_REACH, elevTravel) : -0.6;
        }
        double cost = incidenceCost();
        double zero = incidenceZero();
        return cost > 0.5 && !Double.isNaN(zero) ? zero - ELEV_REACH / cost : -0.6;
    }

    private double slowestNow() {
        if (!lift.known()) {
            return Double.NaN;
        }
        double slowest = speedCarrying(G);
        return slowest < 400.0 ? slowest : Double.NaN;
    }

    // seconds
    private double pathLag() {
        if (squareWing()) {
            return PATH_FOLLOW;
        }
        if (!st.law.square()) {
            return lift.known() ? 1.0 / Math.max(st.pressure * lift.c1(), 0.05) : 1.0;
        }
        return Double.isNaN(pathLagSlow) ? 1.0 : pathLagSlow;
    }

    private double pathLagSlow = Double.NaN;

    private double fastestNow() {
        if (!lift.known() || !elevatorKnown()) {
            return Double.POSITIVE_INFINITY;
        }
        return lift.speedFor(st.pressure, incidenceFloor(), G);
    }

    private double lateralRoom() {
        double room = BANK_OPEN;
        double rollFf = Math.abs(rollPid.ff);
        if (rollFf > 0.05) {
            room = Math.min(room, Math.max(BANK_CAP_FLOOR + Math.toRadians(2.0), ROLL_OUT_TIME / rollFf));
        }
        if (!Double.isNaN(rollShownPerV)) {
            room = Math.min(room, Math.max(BANK_CAP_FLOOR + Math.toRadians(2.0),
                    ROLL_OUT_TIME * 1.2 * rollShownPerV * st.speed));
        }
        if (st.law.square() && Double.isNaN(ailHoldPerTan) && st.speed > 4.0) {
            // lift fix the first bank shrinks with speed squared until holding one has been seen
            double slow = Math.min(1.0, st.speed * st.speed / (FIRST_BANK_SPEED * FIRST_BANK_SPEED));
            room = Math.min(room, Math.max(BANK_CAP_FLOOR + Math.toRadians(2.0), Math.atan(Math.tan(FIRST_BANK) * slow)));
        }
        if (st.law.square()) {
            double nose = 1.0 + 3.0 * Math.max(0.0, Math.tan(FlightState.clamp(st.pitch, 0.0, 1.0)));
            double level = Double.isNaN(ailLevel) ? 0.0 : ailLevel;
            for (int side = 0; side < 2; side++) {
                double cost = ailHoldOf(side);
                if (cost > 1.0E-3) {
                    double share = FlightState.clamp(AIL_HOLD_SHARE + (side == 0 ? level : -level), 0.15, 0.9);
                    room = Math.min(room, Math.max(AIL_HOLD_FLOOR, Math.atan(share / (cost * nose))));
                }
            }
        } else if (!Double.isNaN(ailHoldPerTan) && ailHoldPerTan > 0.3) {
            double nose = 1.0 + 3.0 * Math.max(0.0, Math.tan(FlightState.clamp(st.pitch, 0.0, 1.0)));
            room = Math.min(room, Math.max(BANK_LATERAL_FLOOR + Math.toRadians(2.0), Math.atan(AIL_HOLD_SHARE / (ailHoldPerTan * nose))));
        }
        return room;
    }

    private double ailHoldPerTan = Double.NaN;
    // aileron holding the wings level in the loop's sense
    private double ailLevel = Double.NaN;
    private final double[] ailHoldNum = new double[2], ailHoldDen = new double[2];
    private static final double AIL_HOLD_KEEP = 0.98, AIL_HOLD_DOUBT = 0.5;
    private static final double AIL_HOLD_FLOOR = Math.toRadians(10.0);
    private static final double AIL_HOLD_MOST = FlightCore.AIL_HOLD_SHARE / Math.tan(AIL_HOLD_FLOOR);

    private double ailHoldOf(int side) {
        return ailHoldDen[side] > 0.0 ? Math.min(ailHoldNum[side] / (ailHoldDen[side] + AIL_HOLD_DOUBT), AIL_HOLD_MOST) : 0.0;
    }
    private static final double FIRST_BANK = Math.toRadians(40.0), FIRST_BANK_SPEED = 28.0;
    private int ailSteady, ailLost;
    private int ailOver;
    private static final int AIL_OVER_TICKS = 12;
    private static final double AIL_HOLD_SHARE = 0.55;

    private double bankRoom() {
        return bankRoom(bankCap);
    }

    private double bankRoom(double cap) {
        double room = cap;
        double ff = Math.abs(pitchPid.ff);
        if (ff > 1.0E-3 && st.speed > 4.0) {
            double cost = st.law.square() ? 0.0 : incidenceCost();
            boolean wing = lift.known() && (st.law.square() ? squareTrim() : cost > 0.5);
            double levelAoa = wing ? lift.incidenceFor(st.pressure, st.speed, G) : 0.0;
            double levelElev = wing && st.law.square() ? trimId.elevatorFor(st.speed, levelAoa, elevTravel) : 0.0;
            // counted from the level flight elevator less what the present bank already costs
            double spare = FlightState.clamp(BANK_RESERVE - (elevBase - bankHeld), 0.0, 1.6);
            double lo = 0.0, hi = Math.toRadians(60.0);
            for (int i = 0; i < 12; i++) {
                double mid = 0.5 * (lo + hi);
                double need = ff * G / st.speed * Math.tan(mid) * Math.sin(mid);
                if (wing) {
                    double banked = Math.max(levelAoa, lift.incidenceFor(st.pressure, st.speed, G / Math.cos(mid)));
                    need += st.law.square() ? Math.max(0.0, trimId.elevatorFor(st.speed, banked, elevTravel) - levelElev)
                            : cost * (banked - levelAoa);
                }
                if (need > spare) {
                    hi = mid;
                } else {
                    lo = mid;
                }
            }
            room = Math.min(room, Math.max(Math.min(BANK_CAP_FLOOR, cap), lo));
        }
        room = Math.min(room, lateralRoom());
        if (st.law.square() && gains.tunedRates && gains.turnRadius > 5.0 && gains.turnSpeed > 3.0
                && gains.turnBank > 0.0 && lastMode != ApMode.AUTOTUNE) {
            // lift fix a tune that flew its turn shallow keeps the bank near that
            double flown = gains.turnBank;
            if (flown < Math.toRadians(22.0)) {
                room = Math.min(room, Math.max(BANK_CAP_FLOOR + Math.toRadians(2.0), 1.35 * flown + Math.toRadians(3.0)));
            }
        }
        if (lift.known() && st.speed > 4.0) {
            double most = lift.force(st.pressure, st.speed, incidenceLimit()) / G;
            double carry = most > 1.015 ? Math.acos(1.0 / most) : BANK_CAP_FLOOR;
            room = Math.min(room, Math.max(BANK_CAP_FLOOR, carry));
            if (climbSeen > 40) {
                double budget = Math.max(0.3, 0.85 * climbAvail);
                double lo = 0.0, hi = Math.toRadians(60.0);
                for (int i = 0; i < 12; i++) {
                    double mid = 0.5 * (lo + hi);
                    if (bankPower(mid) > budget) {
                        hi = mid;
                    } else {
                        lo = mid;
                    }
                }
                room = Math.min(room, Math.max(BANK_CAP_FLOOR, lo));
            }
        }
        return room;
    }

    private double bankHeld;
    private double speedBase = Double.NaN;
    private int trimQuiet;
    private double pitchAsked;
    // rad/s and CAP_OPEN per unit of spare travel
    private static final double CAP_CLOSE = Math.toRadians(3.0), CAP_OPEN = Math.toRadians(20.0);

    private void watchAuthority(double pitchCmd, double qTurn, double elevator) {
        if (!airborne || st.speed < 4.0) {
            bankCap = BANK_OPEN;
            ailOver = 0;
            roomPlan = Double.NaN;
            roomPlanOpen = Double.NaN;
            roomLevel = Double.NaN;
            pitchCapUp = PITCH_OPEN;
            pitchCapDown = -PITCH_OPEN;
            thrCap = 1.0;
            shortUp = 0;
            shortDown = 0;
            elevBase = 0.0;
            authBoost = 0.0;
            authShed = 0.0;
            return;
        }
        double effort = elevator * gains.pitchSign;          // nose up positive
        elevBase += (effort - Math.abs(pitchPid.ff) * qTurn - elevBase) * 0.035;
        aoaBase += (st.aoa - aoaBase) * 0.035;
        double held = 0.0;
        if (lift.known() && (st.law.square() ? squareTrim() : incidenceCost() > 0.5)) {
            double cosHeld = Math.max(Math.cos(st.roll), 0.5);
            double levelHeld = lift.incidenceFor(st.pressure, st.speed, G);
            held = Math.max(0.0, elevatorBetween(st.speed, levelHeld,
                    Math.max(levelHeld, lift.incidenceFor(st.pressure, st.speed, G / cosHeld))));
        }
        bankHeld += (held - bankHeld) * 0.035;
        speedBase = Double.isNaN(speedBase) ? st.speed : speedBase + (st.speed - speedBase) * 0.035;
        boolean quiet = Math.abs(st.roll) < Math.toRadians(12.0) && Math.abs(st.q) < Math.toRadians(4.0)
                && Math.abs(st.aoa - aoaBase) < Math.toRadians(2.5) && Math.abs(effort - elevBase) < 0.25
                && tuneOverrideMask == 0 && probeAxis < 0 && Math.abs(st.aoa) < 0.45;
        trimQuiet = quiet ? trimQuiet + 1 : 0;
        if (st.law.square() && trimQuiet > 12) {
            trimId.update(speedBase, aoaBase, elevBase, elevTravel);
            if (trimId.known() && (Double.isNaN(trimSavedA) || Math.abs(trimId.a() - trimSavedA) > 0.004
                    || Math.abs(trimId.b() - trimSavedB) > 0.1)) {
                gains.trimA = trimId.a();
                gains.trimB = trimId.b();
                gains.trimLayout = trimId.layout();
                trimSavedA = trimId.a();
                trimSavedB = trimId.b();
                gainsDirty = true;
            }
        }
        // an elevator near its stop asks for speed but only a level shortfall moves the cruise
        boostTicks = elevBase > BOOST_ON ? boostTicks + 1 : 0;
        boolean levelShort = elevBase - bankHeld > BOOST_ON;
        if (lastMode == ApMode.AUTOTUNE && tuneExpectsSlow && envStep == 6) {
            // not while the tune slows down on purpose to find where the elevator ends
            boostTicks = 0;
            authBoost = 0.0;
        }
        if (boostTicks > 60) {
            if (levelShort && !gains.tunedSpeed && lastIn != null && lastIn.cruiseOverride() <= 1.0 && lastMode != ApMode.AUTOTUNE) {
                boolean spent = tecsThr > 0.97 && filteredVdot < 0.25 && st.speed < cruise;
                if (!spent) {
                    gains.cruise = Math.min(gains.cruise + 0.6 * DT, 200.0);
                    cruiseMoved += 0.6 * DT;
                }
                if (cruiseMoved > 1.0) {
                    cruiseMoved = 0.0;
                    gainsDirty = true;
                }
            } else if (tecsThr > 0.97 && filteredVdot < 0.25 && st.speed < cruise + authBoost) {
                authBoost = Math.max(0.0, authBoost - 0.3 * DT);
            } else {
                authBoost = Math.min(authBoost + 0.6 * DT, 0.8 * Math.max(cruise, 6.0));
            }
        } else if (elevBase < BOOST_OFF) {
            authBoost = Math.max(0.0, authBoost - 0.2 * DT);
        }
        // short of nose-down travel means too fast unless power pitches it up
        boolean powered = lastThrottleOut > gains.trimThrottle + 0.15;
        shedTicks = elevBase < -BOOST_ON && !powered ? shedTicks + 1 : 0;
        if (shedTicks > 60) {
            if (!gains.tunedSpeed && lastIn != null && lastIn.cruiseOverride() <= 1.0 && lastMode != ApMode.AUTOTUNE) {
                gains.cruise = Math.max(4.0, gains.cruise - 0.6 * DT);
                cruiseMoved += 0.6 * DT;
                if (cruiseMoved > 1.0) {
                    cruiseMoved = 0.0;
                    gainsDirty = true;
                }
            } else {
                authShed = Math.min(authShed + 0.6 * DT, 0.5 * Math.max(cruise, 6.0));
            }
        } else if (elevBase > -BOOST_OFF) {
            authShed = Math.max(0.0, authShed - 0.2 * DT);
        }
        // the nose's own rate since the body pitches all through a turn
        double noseRate = st.q * Math.cos(st.roll) - st.r * Math.sin(st.roll);
        boolean up = effort > PINNED;
        boolean down = effort < -PINNED;
        shortUp = up && pitchCmd - st.pitch > Math.toRadians(1.5) && noseRate < Math.toRadians(0.5) ? shortUp + 1 : 0;
        shortDown = down && st.pitch - pitchCmd > Math.toRadians(1.5) && noseRate > Math.toRadians(-0.5) ? shortDown + 1 : 0;

        // nose up limit eases down while pinned and up with spare travel since a snap held a dive
        if (shortUp > 4) {
            pitchCapUp = Math.min(pitchCapUp, pitchAsked);
            pitchCapUp = Math.max(pitchCapUp - CAP_CLOSE * DT, Math.min(st.pitch, levelTrim()) - Math.toRadians(4.0));
        } else if (effort < FREE && pitchCapUp < PITCH_OPEN) {
            pitchCapUp += CAP_OPEN * (FREE - effort) * DT;
            if (pitchCapUp > Math.max(pitchAsked, st.pitch) + Math.toRadians(3.0)) {
                pitchCapUp = PITCH_OPEN;
            }
        }
        double holding = lastAil * gains.rollSign * Math.signum(st.roll);     // negative against the bank
        boolean banked = Math.abs(st.roll) > Math.toRadians(8.0);
        // aileron cost read only in a steady bank the loop holds on its own command
        boolean own = !overridden(0) && Math.abs(st.roll) < Math.toRadians(60.0);
        boolean onCommand = own && banked && Math.abs(telRollCmd) > Math.toRadians(6.0) && telRollCmd * st.roll > 0.0
                && Math.abs(telRollCmd - st.roll) < Math.toRadians(5.0) && Math.abs(st.p) < Math.toRadians(4.0);
        if (st.law.square()) {
            // lift fix tighter since a bank just over its command is rolled out with most of the travel
            onCommand &= Math.abs(telRollCmd - st.roll) < Math.toRadians(2.5) && Math.abs(st.p) < Math.toRadians(3.0);
            boolean level = own && airborne && Math.abs(st.roll) < Math.toRadians(5.0)
                    && Math.abs(telRollCmd) < Math.toRadians(5.0) && Math.abs(st.p) < Math.toRadians(3.0);
            if (level) {
                double now = lastAil * gains.rollSign;
                ailLevel = Double.isNaN(ailLevel) ? now : ailLevel + (now - ailLevel) * 0.02;
            }
        }
        ailSteady = onCommand ? ailSteady + 1 : 0;
        boolean lost = own && banked && holding < -PINNED && Math.abs(st.roll) > Math.abs(telRollCmd) + Math.toRadians(4.0)
                && st.p * Math.signum(st.roll) > -Math.toRadians(1.0);
        ailLost = lost ? ailLost + 1 : 0;
        if (st.law.square()) {
            if (ailSteady > 20 || ailLost > 20) {
                // per side over the wings-level aileron weighed by tan squared so small banks count little
                int side = st.roll > 0.0 ? 0 : 1;
                double tan = Math.tan(Math.abs(st.roll));
                double levelShare = Double.isNaN(ailLevel) ? 0.0 : ailLevel * Math.signum(st.roll);
                ailHoldNum[side] *= AIL_HOLD_KEEP;
                ailHoldDen[side] *= AIL_HOLD_KEEP;
                ailHoldDen[side] += tan * tan;
                if (ailLost > 20) {
                    double cost = Math.min(Math.max(0.3, 1.3 + Math.min(levelShare, 0.0)) / tan, AIL_HOLD_MOST);
                    ailHoldNum[side] = Math.max(ailHoldNum[side] + cost * tan * tan, cost * (ailHoldDen[side] + AIL_HOLD_DOUBT));
                } else {
                    ailHoldNum[side] += Math.max(0.0, levelShare - holding) * tan;
                }
                ailHoldPerTan = Math.max(ailHoldOf(0), ailHoldOf(1));
            }
        } else if (ailSteady > 20 && holding < 0.0 || ailLost > 20) {
            double cost = (ailLost > 20 ? 1.3 : -holding) / Math.tan(Math.abs(st.roll));
            ailHoldPerTan = Double.isNaN(ailHoldPerTan) ? cost : ailHoldPerTan + (cost - ailHoldPerTan) * 0.05;
        }
        // ailerons taking the bank off at 3 deg/s or more or just gone over do not count
        boolean comingOff = Math.abs(st.sideslip) <= 0.22 && st.p * Math.signum(st.roll) < -Math.toRadians(3.0);
        ailOver = banked && holding < -PINNED && !comingOff ? ailOver + 1 : 0;
        boolean lateral = banked && (ailOver > AIL_OVER_TICKS || Math.abs(st.sideslip) > 0.22);
        if (lateral) {
            bankCap = Math.max(BANK_LATERAL_FLOOR, Math.min(bankCap, Math.abs(st.roll)) - Math.toRadians(8.0) * DT);
        } else if (up && Math.abs(st.roll) > Math.toRadians(12.0)) {
            bankCap = Math.max(BANK_CAP_FLOOR, Math.min(bankCap, Math.abs(st.roll)) - Math.toRadians(8.0) * DT);
        } else if (effort < FREE) {
            bankCap = Math.min(BANK_OPEN, bankCap + BANK_REOPEN * DT);
        }
        if (shortDown > 4) {
            pitchCapDown = Math.max(pitchCapDown, pitchAsked);
            pitchCapDown = Math.min(pitchCapDown + CAP_CLOSE * DT, Math.max(st.pitch, levelTrim()) + Math.toRadians(4.0));
            // power off fast with speed to spare and else only down to what level flight takes
            if (st.speed > cruise * 1.05) {
                if (filteredVdot > -1.5) {
                    thrCap = Math.max(0.0, Math.min(thrCap, lastThrottleOut) - 1.0 * DT);
                } else if (filteredVdot < -2.5) {
                    thrCap = Math.min(1.0, thrCap + 1.0 * DT);
                }
            } else {
                double level = Math.min(0.9 * gains.trimThrottle, 0.6);
                thrCap = thrCap > level ? Math.max(level, Math.min(thrCap, lastThrottleOut) - 0.5 * DT)
                        : Math.min(level, thrCap + 1.0 * DT);
            }
        } else if (effort > -FREE) {
            if (pitchCapDown > -PITCH_OPEN) {
                pitchCapDown -= CAP_OPEN * (FREE + effort) * DT;
                if (pitchCapDown < Math.min(pitchAsked, st.pitch) - Math.toRadians(3.0)) {
                    pitchCapDown = -PITCH_OPEN;
                }
            }
            thrCap = Math.min(1.0, thrCap + (thrCap < Math.min(0.9 * gains.trimThrottle, 0.6) ? 1.0 : 0.15) * DT);
        }
    }

    private double cruiseMoved;
    private int boostTicks;
    // authShed is the m/s taken off the demand when short of nose-down travel
    private int shedTicks;
    private double authShed;

    private static double withinAuthority(double limit, double max, double surface, double demand, double rate) {
        boolean pinned = Math.abs(surface) > 0.97 && demand * rate >= 0.0
                && Math.abs(demand) > Math.abs(rate) * 1.15 + Math.toRadians(3.0);
        if (pinned) {
            return Math.max(Math.toRadians(6.0), Math.max(Math.abs(rate) * 1.2, limit * 0.96));
        }
        return Math.min(max, limit + max * 0.004);
    }

    // 1/s so large it puts the rudder on its stop
    private static final double TOP_RUDDER = 3.0;
    private static final double RUDDER_ROLLS = 1.0;

    private static final FlightGains SOFT = new FlightGains();

    private boolean rudderEarned() {
        return (Double.isNaN(gains.rudRoll) || gains.rudRoll <= RUDDER_ROLLS) && !(gains.rudSide > RUDDER_SIDE);
    }

    private static final double RUDDER_SIDE = 0.12;
    // cap on the elevator a radian of incidence costs in the bank hold 1/rad
    private static final double BANK_HOLD_COST = 12.0;
    private double rollShownPerV = Double.NaN;
    private int fullAilTicks;
    private double springState = Double.NaN;
    private boolean balanceOn;
    private double balanceWas;
    private double balanceAsked = Double.NaN;
    private static final double BALANCE_LAG = 0.35;
    // share of the cost fed ahead the loop does the rest in case the fit reads high
    private static final double SPRING_SHARE = 0.8;

    private double rollRateLimit = ROLL_RATE_MAX, pitchRateLimit = PITCH_RATE_MAX;

    private static double bankAllowance(double deficit) {
        return Math.toRadians(Math.max(16.0, 40.0 - (deficit - 12.0) * 0.8));
    }

    private boolean overridden(int axis) {
        return (tuneOverrideMask & (1 << axis)) != 0;
    }

    private static double slewTo(double from, double to, double maxStep) {
        return from + FlightState.clamp(to - from, -maxStep, maxStep);
    }

    private static boolean snapshotFinite(FlightSnapshot s) {
        return Double.isFinite(s.posX() + s.posY() + s.posZ()
                + s.quatX() + s.quatY() + s.quatZ() + s.quatW()
                + s.velX() + s.velY() + s.velZ()
                + s.angX() + s.angY() + s.angZ());
    }

    private void healShapingState() {
        if (!Double.isFinite(lastPDem)) {
            lastPDem = 0;
        }
        if (!Double.isFinite(lastQDem)) {
            lastQDem = 0;
        }
        if (!Double.isFinite(lastRDem)) {
            lastRDem = 0;
        }
        if (!Double.isFinite(lastAil)) {
            lastAil = 0;
        }
        if (!Double.isFinite(lastElev)) {
            lastElev = 0;
        }
        if (!Double.isFinite(lastRud)) {
            lastRud = 0;
        }
        if (!Double.isFinite(filteredVdot)) {
            filteredVdot = 0;
        }
        if (!Double.isFinite(throttleInt)) {
            throttleInt = 0;
        }
        if (!Double.isFinite(pitchInt)) {
            pitchInt = 0;
        }
        if (!Double.isNaN(lastSpeed) && !Double.isFinite(lastSpeed)) {
            lastSpeed = Double.NaN;
        }
    }

    private void rawCascade(Surfaces out, double pRaw, double qRaw, double rRaw, boolean integrate) {
        double pDem = slewTo(lastPDem, pRaw, ROLL_ACC_MAX * DT);
        double qDem = slewTo(lastQDem, qRaw, PITCH_ACC_MAX * DT);
        double rDem = slewTo(lastRDem, rRaw, YAW_ACC_MAX * DT);
        lastPDem = pDem;
        lastQDem = qDem;
        lastRDem = rDem;
        out.aileron = lastAil = slewTo(lastAil, rollPid.update(pDem, st.p, DT, integrate), SURFACE_SLEW);
        out.elevator = lastElev = slewTo(lastElev, pitchPid.update(qDem, st.q, DT, integrate), SURFACE_SLEW);
        out.rudder = lastRud = slewTo(lastRud, yawPid.update(rDem, st.r, DT, integrate), SURFACE_SLEW);
    }

    private double pendingRampHdot;
    private double pendingSinkLimit = Double.NaN;

    // TECS energy loop
    private static final double TECS_HDEM_TCONST = 3.0;
    private static final double TECS_THR_DAMP = 0.5;
    private static final double TECS_PITCH_DAMP = 0.3;
    private static final double TECS_INTEG = 0.3;
    private static final double TECS_VERT_ACC = 7.0;
    // m²/s³ per unit of 1/cos² bank less one twice ArduPilot's default for sail drag
    private static final double BANK_ENERGY = 20.0;
    private static final double KE_TRADE = G * 12.0;
    private static final double TECS_INTEG_PITCH = Math.toRadians(5.0);
    private static final double TECS_THR_SLEW = 1.0;
    private static final double ALPHA_SPEED_BAND = Math.toRadians(6.0);


    private double climbAvail = Double.NaN;
    private int fullPowerTicks;
    private int climbSeen;

    // climb in m/s that holding this bank level costs
    private double bankPower(double roll) {
        if (!lift.known() || st.speed < 4.0) {
            return 0.0;
        }
        double cos = Math.max(Math.cos(roll), 0.5);
        double pv = st.pressure * st.speed;
        double level = lift.incidenceFor(st.pressure, st.speed, G);
        double banked = lift.incidenceFor(st.pressure, st.speed, G / cos);
        return st.speed * Math.max(0.0, Math.tan(banked) / cos - Math.tan(level));
    }
    private double carrySpeed(boolean guessed) {
        if (!squareWing() || behindSpent) {
            return Double.NaN;
        }
        double carries = lift.speedFor(st.pressure, 0.0, G);
        return carries < 0.95 * vMaxNow && carries < 1.25 * Math.max(cruise, 4.0) ? carries : Double.NaN;
    }

    private double behindFor;
    private boolean behindSpent;
    private double behindFrom;

    private boolean underspeedOn;
    private boolean behind;
    private double shedSpeed;
    private double tecsHgtLtd = Double.NaN, tecsHgtLpf, tecsVDem, tecsPitch, tecsThr, tecsSteDotErr, tecsSebInt;

    // 0 balance 1 height alone 2 speed alone for the next tecs() call only
    private int tecsPitchMode;

    private double speedCap() {
        double ahead = st.speed + Math.max(filteredVdot, 0.0) * 0.4;
        double over = (ahead - vMaxNow) / (0.08 * Math.max(vMaxNow, 1.0));
        return 1.0 - FlightState.clamp(over, 0.0, 1.0);
    }

    private static final double PATH_LAG_REF = 0.9, PATH_LAG_MOST = 2.5;

    // s to bring the path to the one asked and the least incidence for it
    private static final double PATH_FOLLOW = 1.2, PATH_LOW_INCIDENCE = Math.toRadians(-14.0);
    private static final double PLANNED_DESCENT = Math.toRadians(13.0);
    private double tecsPath = Double.NaN;
    private double pathSpeed, pathOver;
    private double tecsRateWas = Double.NaN, tecsDemAcc;
    private static final double PATH_LEAD_MOST = 1.5;

    // share of the way the game's engine follows the throttle each tick
    private static final double ENGINE_LERP = 0.15;
    private double thrEngine = Double.NaN, thrSeen, thrSlow, pushSlow, thrustNum, thrustDen;
    private final double[] thrustLine = new double[8];
    private int thrustHead;
    private final double[] thrustLagNum = new double[3], thrustLagDen = new double[3];
    private double thrustSaved;

    private void watchThrust(ApMode mode) {
        if (Double.isNaN(thrEngine) || mode == ApMode.OFF || !airborne || st.speed < 5.0) {
            thrEngine = lastThrottleOut;
            thrSeen = lastThrottleOut;
            thrSlow = lastThrottleOut;
            pushSlow = Double.NaN;
            return;
        }
        // engine lag then the same lag filteredVdot is read with
        thrEngine += (lastThrottleOut - thrEngine) * ENGINE_LERP;
        thrSeen += (thrEngine - thrSeen) * 0.15;
        double push = filteredVdot + G * st.climbRate / Math.max(st.speed, 3.0);
        if (st.law.square() && lift.known()) {
            // plus what the wing's push leans back or the thrust reads a third short
            push += lift.force(st.pressure, Math.max(st.speed, 3.0), st.aoa) * Math.sin(st.aoa);
        }
        if (Double.isNaN(pushSlow)) {
            pushSlow = push;
            thrSlow = thrSeen;
        }
        double x = thrSeen - thrSlow;
        double y = push - pushSlow;
        thrSlow += (thrSeen - thrSlow) * 0.03;
        pushSlow += (push - pushSlow) * 0.03;
        thrustLine[thrustHead] = x;
        thrustHead = (thrustHead + 1) % thrustLine.length;
        if (Math.abs(st.roll) < Math.toRadians(40.0) && Math.abs(st.q) < Math.toRadians(12.0)) {
            for (int k = 0; k < thrustLagNum.length; k++) {
                double then = thrustLine[(thrustHead + thrustLine.length - 1 - 2 * k) % thrustLine.length];
                if (Math.abs(then) > 0.03) {
                    thrustLagNum[k] = thrustLagNum[k] * 0.9995 + then * y;
                    thrustLagDen[k] = thrustLagDen[k] * 0.9995 + then * then;
                }
            }
            int best = 0;
            for (int k = 1; k < thrustLagNum.length; k++) {
                if (thrustLagDen[k] > 0.3 && thrustLagNum[k] / thrustLagDen[k] > thrustLagNum[best] / Math.max(thrustLagDen[best], 1.0E-9)) {
                    best = k;
                }
            }
            thrustNum = thrustLagNum[best];
            thrustDen = thrustLagDen[best];
            if (thrustDen > 0.3) {
                double seen = FlightState.clamp(thrustNum / thrustDen, 0.3, 80.0);
                if (Math.abs(seen - thrustSaved) > 0.12 * Math.max(thrustSaved, 0.5)) {
                    gains.thrustAcc = seen;
                    thrustSaved = seen;
                    gainsDirty = true;
                }
            }
        }
    }

    // m/s² full throttle is worth along the path or the saved figure until measured
    private double thrustNow() {
        return thrustDen > 0.3 ? FlightState.clamp(thrustNum / thrustDen, 0.3, 80.0) : gains.thrustAcc;
    }

    // m/s² the incidence flown costs along the path over level flight lagged 0.25 s
    private double leanSlow;
    private double leanBase;
    private static final double LEAN_QUIET = 0.35;

    private static final double THROTTLE_TIME = 1.2;

    // Returns throttle and pitchCmd for a height and a speed
    private double[] tecs(double hDem, double vDem) {
        int pitchMode = tecsPitchMode;
        tecsPitchMode = 0;
        double rampFf = pendingRampHdot;
        pendingRampHdot = 0.0;
        double sinkLimit = pendingSinkLimit;
        pendingSinkLimit = Double.NaN;
        if (floorApply && !Double.isNaN(curFloor) && hDem < curFloor) {
            hDem = curFloor;
            protTripped = true;
            rampFf = Math.max(rampFf, 0.0);       // the floor is level so no ramp down into it
        }
        double tau = gains.tTime;
        double integ = TECS_INTEG;
        double damp = TECS_PITCH_DAMP;
        if (lift.known()) {
            double lag = pathLag();
            tau = FlightState.clamp(3.0 * lag, tau, 12.0);
            double slow = FlightState.clamp(lag / PATH_LAG_REF, 1.0, PATH_LAG_MOST);
            integ = TECS_INTEG / (slow * slow);
            damp = TECS_PITCH_DAMP * slow;
        }
        double v = Math.max(st.speed, 3.0);
        double climbMax = gains.climbMax;
        double sinkMax = gains.sinkMax;
        if (Double.isNaN(climbAvail)) {
            climbAvail = climbMax;
        }
        // climbAvail is read wings level with the bank's cost added back near the speed asked
        double bankCost = bankPower(st.roll);
        if (airborne && tecsThr > 0.97 && lastThrottleOut > 0.97) {
            if (++fullPowerTicks > 30 && Math.abs(st.speed - tecsVDem) < 0.1 * Math.max(tecsVDem, 4.0)) {
                climbAvail += (st.climbRate + st.speed * filteredVdot / G + bankCost - climbAvail) * 0.03;
                climbSeen = Math.min(climbSeen + 1, 1000);
            }
        } else {
            fullPowerTicks = 0;
            climbAvail = Math.min(climbMax, climbAvail + 0.05 * DT);
        }
        double climbRamp = Math.min(climbMax, Math.max(0.8, 0.9 * (climbAvail - bankCost)));
        double sinkRamp = sinkMax * (1.0 - FlightState.clamp((elevBase - 0.35) / 0.45, 0.0, 0.8));
        if (squareTrim() && lift.known()) {
            // the wing's limit below judges the sink better than the up elevator in use
            sinkRamp = sinkMax;
        }
        if (st.law.square()) {
            sinkRamp = Math.min(sinkRamp, v * Math.sin(PLANNED_DESCENT));
            if (lift.known()) {
                double stop = FlightState.clamp(lift.force(st.pressure, v, incidenceLimit()) - G / Math.max(Math.cos(st.roll), 0.5),
                        0.3, TECS_VERT_ACC);
                sinkRamp = Math.min(sinkRamp, Math.max(1.0, 0.7 * TECS_HDEM_TCONST * stop));
            }
        }
        double steDotMax = G * climbMax;
        double steDotMin = -G * sinkMax;
        double steRange = steDotMax - steDotMin;
        double cosRoll = Math.cos(st.roll);
        if (Double.isNaN(tecsHgtLtd)) {
            tecsHgtLtd = st.posY;
            tecsHgtLpf = st.posY;
            tecsVDem = st.speed;
            tecsPitch = st.pitch;
            tecsPath = Double.NaN;
            tecsRateWas = Double.NaN;
            tecsDemAcc = 0.0;
            pathSpeed = 0.0;
            pathOver = 0.0;
            tecsThr = lastThrottleOut;
            tecsSteDotErr = 0.0;
            tecsSebInt = 0.0;
            throttleInt = 0.0;
        }

        if (pitchMode == 2) {
            // speed alone so the height demand follows the aircraft to start from afterwards
            hDem = st.posY;
            tecsHgtLtd = st.posY;
            tecsHgtLpf = st.posY;
        }

        vDem = speedAsked(vDem);
        // a speed the engines cannot give is let go while short and given back off full power
        if (pitchMode == 0) {
            // short is judged on the energy not on the speed alone
            double energyRate = st.climbRate + st.speed * filteredVdot / G;
            boolean short_ = tecsThr > 0.97 && fullPowerTicks > 30 && st.posY < hDem - 2.0
                    && energyRate < 0.5 && filteredVdot < 0.25;
            // lift fix sheds no speed below carrySpeed and flies back up to it before climbing
            double carries = carrySpeed(true);
            boolean reach = !Double.isNaN(carries);
            // never near the ground or the floor nor taking off or landing as it costs height
            boolean clear = (!floorApply || Double.isNaN(curFloor) || st.posY > curFloor + 15.0)
                    && lastMode != ApMode.TAKEOFF && (lastMode != ApMode.LAND || landPhase == 0)
                    && (Double.isNaN(groundAlt) || st.posY > groundAlt + 25.0);
            if (reach) {
                boolean was = behind;
                behind = behind ? st.speed < 0.995 * carries && tecsThr > 0.9
                        : clear && tecsThr > 0.97 && fullPowerTicks > 30 && energyRate < 0.5 && st.speed < 0.97 * carries;
                if (behind && !was) {
                    behindFrom = st.posY;
                }
            } else {
                behind = false;
            }
            if (behind && st.posY < behindFrom - 15.0) {
                behindSpent = true;
                behind = false;
            }
            if (behind) {
                short_ = false;
                shedSpeed = Math.max(0.0, shedSpeed - 1.5 * DT);
                vDem = Math.max(vDem, carrySpeed(true));
                behindFor += DT;
                if (behindFor > 15.0) {
                    behindSpent = true;
                    behind = false;
                }
            } else if (reach && st.speed > carrySpeed(true)) {
                behindFor = Math.max(0.0, behindFor - 0.25 * DT);
            }
            double keep = reach ? Math.max(vMinNow * 1.1, carries) : vMinNow * 1.1;
            if (short_) {
                shedSpeed = Math.min(shedSpeed + 1.5 * DT, Math.max(0.0, vDem - keep));
                if (!gains.tunedSpeed && lastIn != null && lastIn.cruiseOverride() <= 1.0 && lastMode != ApMode.AUTOTUNE) {
                    // untuned cruise walks down to the speed flown and below it only with elevator to spare
                    if ((elevBase < BOOST_ON - 0.12 || gains.cruise > st.speed + 0.3) && (!reach || gains.cruise > carries)) {
                        gains.cruise = Math.max(4.0, gains.cruise - 1.5 * DT);
                    }
                    shedSpeed = 0.0;
                }
            } else if (tecsThr < 0.85) {
                shedSpeed = Math.max(0.0, shedSpeed - 0.5 * DT);
            }
            vDem = Math.max(vDem - shedSpeed, Math.min(vDem, keep));
        } else {
            behind = false;
        }
        double vDemEff = hDem - st.posY > -5.0 ? bankedSpeed(vDem, cosRoll) : vDem;
        if (squareWing() && pitchMode == 0) {
            vDemEff = FlightState.clamp(vDemEff + pathSpeed, Math.min(vDemEff, vMinNow * 1.1), Math.max(vDemEff, vMaxNow * 0.92));
        }
        // speed demand starts from the speed flown and under the height drops as fast as it climbs
        if (vDemEff < tecsVDem && tecsVDem > st.speed) {
            tecsVDem = Math.max(vDemEff, st.speed);
        } else if (vDemEff > tecsVDem && tecsVDem < st.speed) {
            tecsVDem = Math.min(vDemEff, st.speed);
        }
        double vPrev = tecsVDem;
        double slowing = 0.5 * steDotMin / v - (hDem - st.posY > 2.0 ? G * climbRamp / v : 0.0);
        tecsVDem = FlightState.clamp(vDemEff, tecsVDem + slowing * DT, tecsVDem + 0.5 * steDotMax / v * DT);
        double vRateDem = (tecsVDem - vPrev) / DT;
        double hgtRateDem;
        if (rampFf != 0.0) {
            tecsHgtLtd = hDem;
            tecsHgtLpf = hDem;
            hgtRateDem = FlightState.clamp(rampFf, -sinkRamp, climbRamp);
        } else {
            tecsHgtLtd = FlightState.clamp(hDem, tecsHgtLtd - sinkRamp * DT, tecsHgtLtd + climbRamp * DT);
            tecsHgtLtd = FlightState.clamp(tecsHgtLtd, st.posY - 1.5 * tau * sinkMax, st.posY + 1.5 * tau * climbMax);
            double prev = tecsHgtLpf;
            tecsHgtLpf += (tecsHgtLtd - tecsHgtLpf) * (DT / (DT + TECS_HDEM_TCONST));
            hgtRateDem = (tecsHgtLpf - prev) / DT;
        }
        double hgtDem = tecsHgtLpf;
        if (!Double.isNaN(tecsRateWas)) {
            tecsDemAcc += ((hgtRateDem - tecsRateWas) / DT - tecsDemAcc) * 0.15;
        }
        tecsRateWas = hgtRateDem;
        telHDem = hDem;
        telVDem = tecsVDem;
        telVdotDem = vRateDem;
        // overall climb asked of the aircraft read by the bank limiter and the adaptor
        lastHdotDem = FlightState.clamp(hgtRateDem + (hgtDem - st.posY) / tau, -sinkRamp, climbRamp);

        double speDem = G * hgtDem;
        double skeDem = 0.5 * tecsVDem * tecsVDem;
        double speDotDem = G * hgtRateDem;
        double skeDotDem = v * vRateDem;
        double speEst = G * st.posY;
        double skeEst = 0.5 * st.speed * st.speed;
        double speDot = G * st.climbRate;
        double skeDot = st.speed * filteredVdot;

        boolean powerKnown = st.law.square() && thrustNow() > 0.3;
        boolean powerFlown = powerKnown && pitchMode == 0;
        double bankLoss = 0.0;
        if (cosRoll < 0.985) {
            double cos = Math.max(cosRoll, 0.5);
            bankLoss = BANK_ENERGY * (1.0 / (cos * cos) - 1.0) * gains.tBankThr / 0.55;
        }
        if (powerKnown && lift.known()) {
            bankLoss = G * bankPower(st.roll) * gains.tBankThr / 0.55;
            // incidence cost is over level flight at cruise where trimThrottle was found
            double levelAoa = lift.incidenceFor(st.pressure, Math.max(cruise, 3.0), G);
            double lean = lift.force(st.pressure, v, st.aoa) * Math.sin(st.aoa) - G * Math.sin(levelAoa);
            // negative too as nose under the path the push leans forward and pulls
            leanSlow += (FlightState.clamp(lean, -4.0, 6.0) - leanSlow) * 0.2;
            leanBase += (leanSlow - leanBase) * 0.04;
            double off = leanSlow - leanBase;
            double leanNow = leanBase + off - FlightState.clamp(off, -LEAN_QUIET, LEAN_QUIET);
            bankLoss = leanNow < 0.0 ? v * leanNow : Math.max(bankLoss, v * leanNow);
        }

        // powerFlown flies the throttle for speed and the nose for height till power runs out
        double trim = levelTrim();
        double pitchMax = Math.max(0.02, Math.min(pitchCeil(), pitchCapUp) - trim);
        double pitchMin = Math.min(-0.02, Math.max(pitchFloor(), pitchCapDown) - trim);
        if (squareWing()) {
            // lift fix limits are paths around level up 1.5 times the best climb and four degrees
            double up = FlightState.clamp(1.5 * Math.asin(FlightState.clamp(climbMax / v, 0.0, 0.5)) + Math.toRadians(4.0),
                    Math.toRadians(8.0), Math.toRadians(25.0));
            double down = FlightState.clamp(Math.asin(FlightState.clamp(1.25 * sinkRamp / v, 0.0, 0.5)) + Math.toRadians(1.0),
                    Math.toRadians(4.0), Math.toRadians(25.0));
            pitchMax = Math.max(0.02, Math.min(trim + up, pitchCapUp) - trim);
            pitchMin = Math.min(-0.02, Math.max(trim - down, pitchCapDown) - trim);
        }
        if (!Double.isNaN(sinkLimit)) {
            pitchMin = Math.max(pitchMin, -Math.asin(FlightState.clamp(sinkLimit / v, 0.0, 0.5)));
        }
        underspeedOn = underspeedOn ? st.speed < vMinNow * 1.09 : st.speed < vMinNow * 1.03;
        boolean underspeed = underspeedOn || behind;
        // nose limits shrink with elevator held the other way except nose-down when short of speed
        double shortOfSpeed = !st.law.square() ? 0.0 : pitchMode == 2 || underspeed ? 1.0
                : FlightState.clamp((tecsVDem - st.speed) / (0.06 * Math.max(tecsVDem, 4.0)), 0.0, 1.0);
        if (!(squareTrim() && lift.known())) {
            pitchMin *= 1.0 - FlightState.clamp((elevBase - 0.35) / 0.45, 0.0, 0.8) * (1.0 - shortOfSpeed);
        }
        pitchMax *= 1.0 - FlightState.clamp((-elevBase - 0.35) / 0.45, 0.0, 0.8);

        double slow = FlightState.clamp((st.aoa - (gains.alphaMax - ALPHA_SPEED_BAND)) / (ALPHA_SPEED_BAND * 0.7), 0.0, 1.0);
        double skeW = pitchMode == 1 ? 0.0 : pitchMode == 2 ? 2.0 : underspeed ? 2.0 : 1.0 + slow;
        if (powerFlown && !underspeed) {
            double band = 0.05 * Math.max(tecsVDem, 4.0);
            double spent = tecsThr > 0.97 ? FlightState.clamp((tecsVDem - st.speed) / band, 0.0, 1.0)
                    : tecsThr < 0.03 ? FlightState.clamp((st.speed - tecsVDem) / band, 0.0, 1.0) : 0.0;
            skeW = FlightState.clamp(spent + 2.0 * slow, 0.0, 2.0);
        }
        double speW = 2.0 - skeW;
        double keErr = skeDem - skeEst;
        if (!underspeed && pitchMode == 0) {
            keErr = FlightState.clamp(keErr, -KE_TRADE, KE_TRADE);
        }
        double sebErr = (speDem - speEst) * speW - keErr * skeW;
        double sebDotDem = speDotDem * speW - skeDotDem * skeW;
        double sebDotErr = sebDotDem - (speDot * speW - skeDot * skeW);
        telEbErr = sebErr / G;
        double gainInv = v * tau * G;
        double temp = sebErr + 0.5 * sebDotDem * tau + sebDotErr * damp;
        if (powerFlown && skeW < 1.0) {
            // height alone has double weight so error and damping count once and the rate whole
            double once = 1.0 / Math.max(speW, 1.0);
            temp = sebErr * once + 0.5 * sebDotDem * tau + sebDotErr * damp * once;
        }
        // the integrator only trims so it sees three degrees of error at most and holds five
        double integIn = FlightState.clamp(sebErr, -gainInv * 0.05, gainInv * 0.05) * integ;
        double unc = (temp + tecsSebInt) / gainInv;
        if (unc > pitchMax) {
            integIn = Math.min(integIn, (pitchMax - unc) * gainInv);
            if (st.law.square()) {
                // the integrator may unwind what it holds that way but not past zero
                integIn = Math.max(integIn, Math.min(0.0, -Math.max(tecsSebInt, 0.0) / DT));
            }
        } else if (unc < pitchMin) {
            integIn = Math.max(integIn, (pitchMin - unc) * gainInv);
            if (st.law.square()) {
                integIn = Math.min(integIn, Math.max(0.0, -Math.min(tecsSebInt, 0.0) / DT));
            }
        }
        double integMin = gainInv * (pitchMin - 0.0783) - temp;
        double integMax = gainInv * (pitchMax + 0.0783) - temp;
        double integRange = integMax - integMin;
        double integDelta = FlightState.clamp(integIn * DT, -integRange * 0.1, integRange * 0.1);
        integMin = Math.min(integMin, tecsSebInt);
        integMax = Math.max(integMax, tecsSebInt);
        tecsSebInt = FlightState.clamp(tecsSebInt + integDelta, integMin, integMax);
        tecsSebInt = FlightState.clamp(tecsSebInt, -gainInv * TECS_INTEG_PITCH, gainInv * TECS_INTEG_PITCH);
        pitchInt = tecsSebInt / gainInv;
        double pitchRel = FlightState.clamp((temp + tecsSebInt) / gainInv, pitchMin, pitchMax);
        double pitchCmd = trim + pitchRel;
        double vertAcc = TECS_VERT_ACC;
        if (lift.known()) {
            vertAcc = FlightState.clamp(lift.force(st.pressure, v, incidenceLimit()) - G, 1.0, TECS_VERT_ACC);
        }
        double pitchStep = DT * vertAcc / v;
        if (squareWing()) {
            // lift fix the nose is the path flown plus the incidence that bends it in PATH_FOLLOW
            double gamma = Math.asin(FlightState.clamp(st.climbRate / v, -0.7, 0.7));
            if (Double.isNaN(tecsPath)) {
                tecsPath = gamma;
            }
            tecsPath = FlightState.clamp(pitchRel, tecsPath - pitchStep, tecsPath + pitchStep);
            double level = G * Math.cos(gamma);
            double most = Math.max(0.0, lift.force(st.pressure, v, incidenceLimit()) - level);
            double least = Math.min(0.0, lift.force(st.pressure, v, Math.max(incidenceFloor(), PATH_LOW_INCIDENCE)) - level);
            double lead = FlightState.clamp(tecsDemAcc, -PATH_LEAD_MOST, PATH_LEAD_MOST);
            double want = v * (tecsPath - gamma) / PATH_FOLLOW + lead;
            double bend = FlightState.clamp(want, least, most);
            double effort = lastElev * gains.pitchSign;
            double short_ = Math.max(want - most, effort > PINNED ? Math.max(want, 0.0) : 0.0);
            double over = Math.max(least - want, effort < -PINNED ? Math.max(-want, 0.0) : 0.0);
            double help = FlightState.clamp((Math.max(short_, 0.0) - Math.max(over, 0.0)) * v / (2.0 * G), -0.15 * v, 0.15 * v);
            pathSpeed += (help - pathSpeed) * (Math.abs(help) > Math.abs(pathSpeed) ? 0.1 : 0.02);
            pathOver = Math.max(over, 0.0);
            // within ten degrees of the level flight incidence whatever the fit says
            double flat = lift.incidenceFor(st.pressure, v, level);
            pitchCmd = gamma + FlightState.clamp(lift.incidenceFor(st.pressure, v, level + bend),
                    flat - Math.toRadians(10.0), flat + Math.toRadians(10.0));
        } else {
            pitchCmd = FlightState.clamp(pitchCmd, tecsPitch - pitchStep, tecsPitch + pitchStep);
        }

        double speErrMax = Math.max(skeEst - 0.5 * vMinNow * vMinNow, 0.0);
        double speErrMin = Math.min(skeEst - 0.5 * vMaxNow * vMaxNow, 0.0);
        double steErr = FlightState.clamp(speDem - speEst, speErrMin, speErrMax) + skeDem - skeEst;
        double steDotDem = FlightState.clamp(speDotDem + skeDotDem, steDotMin, steDotMax);
        if (powerFlown) {
            steErr = skeDem - skeEst;
            double coming = Math.max(0.0, lastHdotDem - st.climbRate);
            // a climb the elevator cannot stop is not paid for
            double unpaid = FlightState.clamp(pathOver, 0.0, 1.0) * Math.max(0.0, st.climbRate - lastHdotDem);
            steDotDem = FlightState.clamp(speDot + 0.7 * G * coming - G * unpaid + skeDotDem, steDotMin, steDotMax);
        }
        tecsSteDotErr += (steDotDem - speDot - skeDot - tecsSteDotErr) * 0.1;
        double kSte = 1.0 / (tau * steRange);
        double ff = gains.trimThrottle + (steDotDem + bankLoss) / steRange;
        if (powerKnown) {
            double range = thrustNow() * v;
            kSte = 1.0 / (Math.min(tau, THROTTLE_TIME) * range);
            ff = gains.trimThrottle + (steDotDem + bankLoss) / range;
        }
        double demand = FlightState.clamp((steErr + tecsSteDotErr * TECS_THR_DAMP) * kSte + ff, 0.0, 1.0);
        demand = FlightState.clamp(demand, tecsThr - TECS_THR_SLEW * DT, tecsThr + TECS_THR_SLEW * DT);
        tecsThr = demand;
        double intMax = FlightState.clamp(1.0 - demand + 0.1, -0.5, 0.5);
        double intMin = FlightState.clamp(-demand - 0.1, -0.5, 0.5);
        throttleInt = FlightState.clamp(throttleInt + steErr * TECS_INTEG * DT * kSte, intMin, intMax);
        double throttle = Math.min(FlightState.clamp(demand + throttleInt, 0.0, 1.0), speedCap());

        // protections in rising order of authority first angle of attack
        if (st.speed > 4.0) {
            double room = gains.alphaMax - st.aoa;
            if (pitchCmd > st.pitch + room) {
                pitchCmd = st.pitch + room;
                if (room < 0.0) {
                    throttle = 1.0;
                    protTripped = true;
                }
            }
        }
        if (underspeed) {
            // stall protection full power as the pitch already flies speed alone
            throttle = 1.0;
            protTripped = true;
            if (st.law.square()) {
                // and the loop's throttle with it so it comes off at the slew rate afterwards
                tecsThr = 1.0;
            }
        }
        // emergency terrain pull-up overrides everything except stall protection
        if (floorApply && !Double.isNaN(curFloor) && st.posY < curFloor - 2.0
                && st.aoa < gains.alphaMax && !underspeedOn) {
            pitchCmd = Math.max(pitchCmd, Math.min(trim + pitchMax, st.pitch + gains.alphaMax - st.aoa));
            throttle = 1.0;
            protTripped = true;
        }
        tecsPitch = pitchCmd;
        double bankFf = 0.0;
        double bankAlpha = 0.0;
        if (lift.known() && cosRoll < 0.995 && st.speed > 4.0) {
            double pvNow = st.pressure * st.speed;
            double level = G * Math.cos(st.pitch);
            double cos = Math.max(cosRoll, 0.5);
            double levelAoa = lift.incidenceFor(st.pressure, st.speed, level);
            double bankAoa = Math.min(lift.incidenceFor(st.pressure, st.speed, level / cos), Math.max(incidenceLimit(), levelAoa));
            bankAlpha = Math.max(0.0, bankAoa - levelAoa);
            bankFf = FlightState.clamp(bankAoa - levelAoa, 0.0, Math.toRadians(10.0));
        }
        tecsBankFf += (bankFf - tecsBankFf) * 0.25;
        tecsBankAlpha += (bankAlpha - tecsBankAlpha) * 0.25;
        double plain = pitchCmd;
        if (st.speed > 4.0) {
            pitchCmd = Math.min(pitchCmd + tecsBankFf, Math.max(pitchCmd, st.pitch + gains.alphaMax - st.aoa));
        }
        // only what the limit let the bank add is passed on or the spring reads nose down
        bankPitchNow = FlightState.clamp(pitchCmd - plain, 0.0, Math.max(tecsBankFf, 0.0));
        bankAlphaNow = tecsBankFf > 1.0E-4 ? tecsBankAlpha * bankPitchNow / tecsBankFf : 0.0;
        return new double[] {throttle, pitchCmd};
    }

    private boolean squareWing() {
        return st.law.square() && lift.known() && st.speed > 4.0;
    }

    private double levelTrim() {
        if (squareWing()) {
            trimHeld = FlightState.clamp(lift.incidenceFor(st.pressure, Math.max(Double.isNaN(speedSlow) ? st.speed : speedSlow, 4.0), G),
                    -0.35, 0.35);
            return trimHeld;
        }
        // wing lost for a moment so where it last was
        return st.law.square() && !Double.isNaN(trimHeld) ? trimHeld : gains.trimPitch;
    }

    private double speedSlow = Double.NaN;
    private double trimHeld = Double.NaN;

    private double pitchCeil() {
        return FlightState.clamp(Math.max(gains.climbPitch, gains.trimPitch) + 0.12, gains.trimPitch + 0.14, 0.5);
    }

    private double pitchFloor() {
        // at least eight degrees under the trim even when it sank best nose up
        double measured = Math.min(Math.min(-0.05, gains.sinkPitch - 0.12), gains.trimPitch - 0.14);
        return Math.max(adaptor.liftExcess ? -0.6 : -0.45, measured);
    }

    private double speedAsked(double vDem) {
        return Math.max(Math.min(vDem + authBoost, Math.max(vDem, vMaxNow)) - authShed, Math.min(vDem, vMinNow * 1.1));
    }

    private double bankedSpeed(double vDem, double cosRoll) {
        return cosRoll < 0.94 ? Math.min(vMaxNow * 0.92, vDem * (1.0 + gains.tBankSpd * (1.0 - cosRoll))) : vDem;
    }

    private double l1Roll(double ax, double az, double bx, double bz) {
        return l1Roll(st.posX, st.posZ, st.track, st.groundSpeed, ax, az, bx, bz);
    }

    private static double l1Roll(double x, double z, double track, double speed,
            double ax, double az, double bx, double bz) {
        double speedH = Math.max(speed, 3.0);
        double l1 = Math.max(30.0, L1_PERIOD / Math.PI * speedH);
        double abx = bx - ax;
        double abz = bz - az;
        double len2 = abx * abx + abz * abz;
        double cx;
        double cz;
        if (len2 < 1.0) {
            cx = bx;
            cz = bz;
        } else {
            double len = Math.sqrt(len2);
            double t = ((x - ax) * abx + (z - az) * abz) / len2;
            double carrotT = FlightState.clamp(t, 0.0, 1.0) + l1 / len;
            if (carrotT >= 1.0) {
                cx = bx;
                cz = bz;
            } else {
                cx = ax + abx * carrotT;
                cz = az + abz * carrotT;
            }
        }
        double bearing = Math.atan2(cx - x, -(cz - z));
        double eta = FlightState.clamp(FlightState.wrapAngle(bearing - track), -1.48, 1.48);
        double latAcc = 2.0 * speedH * speedH / l1 * Math.sin(eta);
        return FlightState.clamp(Math.atan(latAcc / G), -BANK_MAX, BANK_MAX);
    }

    // bank to bring the ground track round to a bearing
    private double headingRoll(double targetYaw) {
        return headingRoll(st.track, targetYaw);
    }

    private static double headingRoll(double track, double targetYaw) {
        return FlightState.clamp(FlightState.wrapAngle(targetYaw - track) * 1.1,
                -BANK_MAX * 0.8, BANK_MAX * 0.8);
    }

    // one-way attack planning

    private double resolveAttackSpeed(FlightInput in) {
        if (in.attackSpeed() > 1.0) {
            return FlightState.clamp(in.attackSpeed(), vMinNow * 1.1, vMaxNow);
        }
        return FlightState.clamp(vMinNow * 1.35, vMinNow * 1.15, Math.min(vMaxNow, gains.cruise));
    }

    private double normalDiveRad(FlightInput in) {
        double wanted = in.diveAngleDeg() >= 5.0
                ? Math.toRadians(FlightState.clamp(in.diveAngleDeg(), 10.0, 80.0))
                : Math.toRadians(28.0);
        return Math.min(wanted, terminalDiveCap(in));
    }

    private static final double EMERG_ON = 1.0;
    private static final double EMERG_OFF = 0.75;

    private double terminalDiveCap(FlightInput in) {
        double travel = in.limits() != null ? in.limits().maxPitchDeflection() : Math.toRadians(25);
        double free = FlightState.clamp(travel * 2.2, Math.toRadians(25), Math.toRadians(70));
        if (in.gyroMode() == FlightInput.GYRO_NONE) {
            return free;
        }
        // gyro level 0 holds hardest and 15 not at all which is what commandable gets
        int level = in.gyroCommandable() ? 15 : clampSignal(in.gyroPitchStatic());
        double freedomNow = level / 15.0;
        if (freedomNow > 0.97) {
            return free;
        }
        double measured = Math.abs(gains.sinkPitch);
        double freedomThen = gains.sinkPitchGyro >= 0.0
                ? FlightState.clamp(gains.sinkPitchGyro / 15.0, 0.05, 1.0) : freedomNow;
        double scaled = measured > Math.toRadians(2)
                ? measured * (freedomNow / Math.max(freedomThen, 0.05))
                : free * freedomNow;
        return FlightState.clamp(Math.min(free, scaled), Math.toRadians(6), Math.toRadians(70));
    }

    private double climbCap(double vNow) {
        return Math.asin(FlightState.clamp(gains.climbMax / vNow, 0.0, 0.9));
    }

    // modes

    private Surfaces fbwa(FlightInput in) {
        Surfaces out = new Surfaces();
        fbwaThrottle = FlightState.clamp(fbwaThrottle + in.pilotThrottle() * FBWA_THROTTLE_RATE * DT, 0.0, 1.0);
        fbwaRollStick = slewTo(fbwaRollStick, in.pilotTurn(), FBWA_STICK_RATE * DT);
        fbwaPitchStick = slewTo(fbwaPitchStick, in.pilotClimb(), FBWA_STICK_RATE * DT);
        double rollCmd = fbwaRollStick * fbwaBankLimit(in, st.speed);
        double trim = levelTrim();
        double ceil = in.fbwaPitchUp();
        double floor = -in.fbwaPitchDown();
        // full stick reaches either limit however far off centre the trim sits
        double pitchCmd = trim + fbwaPitchStick
                * (fbwaPitchStick > 0.0 ? Math.max(0.0, ceil - trim) : Math.max(0.0, trim - floor));
        if (gains.trimThrottle > 0.01 && fbwaThrottle < gains.trimThrottle) {
            pitchCmd -= FBWA_PITCH_DOWN * (gains.trimThrottle - fbwaThrottle) / gains.trimThrottle;
        }
        out.throttle = fbwaThrottle;
        // on the ground the integrators would only wind up against it
        cascade(out, rollCmd, FlightState.clamp(pitchCmd, floor, ceil), !onGround());
        phase = Lang.tr("phase.fbwa", throttlePercent());
        return out;
    }

    private double fbwaBankLimit(FlightInput in, double speed) {
        double limit = in.fbwaRoll();
        if (vMinNow < 1.0) {
            return limit;
        }
        double ratio = vMinNow / Math.max(speed, 1.0);
        double carried = ratio >= 1.0 ? FBWA_BANK_FLOOR : Math.max(Math.acos(ratio * ratio), FBWA_BANK_FLOOR);
        return Math.min(limit, carried);
    }

    private int throttlePercent() {
        return (int) Math.round(fbwaThrottle * 100.0);
    }

    private Surfaces fbwb(FlightInput in) {
        Surfaces out = new Surfaces();
        double altDem = holdAlt;
        // after a key the hold follows the aircraft until the sink dies out or the wings level
        if (in.pilotClimb() != 0) {
            double factor = in.stabClimbFactor() > 0.01
                    ? FlightState.clamp(in.stabClimbFactor(), 0.2, 5.0) : 1.0;
            double rate = FlightState.clamp(Math.signum(in.pilotClimb()) * PILOT_CLIMB_RATE * factor,
                    -gains.sinkMax, gains.climbMax);
            // the held height never runs away from an aircraft that cannot keep the rate
            holdAlt = FlightState.clamp(holdAlt + rate * DT, st.posY - PILOT_ALT_LEAD, st.posY + PILOT_ALT_LEAD);
            altDem = holdAlt;
            pendingRampHdot = rate;
            fbwbAltCapture = true;
            fbwbAltTicks = 0;
        } else if (fbwbAltCapture) {
            holdAlt = st.posY;
            altDem = holdAlt;
            if (Math.abs(st.climbRate) < FBWB_CAPTURE_VS || ++fbwbAltTicks > FBWB_CAPTURE_TICKS) {
                fbwbAltCapture = false;
            }
        }
        double rollCmd;
        if (in.pilotTurn() != 0) {
            holdYaw = st.track;
            rollCmd = Math.signum(in.pilotTurn()) * PILOT_BANK;
            fbwbHdgCapture = true;
            fbwbHdgTicks = 0;
        } else if (fbwbHdgCapture) {
            holdYaw = st.track;
            rollCmd = 0.0;
            if (Math.abs(st.roll) < FBWB_CAPTURE_BANK || ++fbwbHdgTicks > FBWB_CAPTURE_TICKS) {
                fbwbHdgCapture = false;
            }
        } else {
            rollCmd = headingRoll(holdYaw);
        }
        double[] tp = tecs(altDem, cruise);
        out.throttle = tp[0];
        cascade(out, rollCmd, tp[1], true);
        if (in.pilotClimb() != 0 || in.pilotTurn() != 0) {
            phase = Lang.tr("phase.manual",
                    in.pilotClimb() > 0 ? Lang.tr("phase.manual.climb")
                            : in.pilotClimb() < 0 ? Lang.tr("phase.manual.descend") : Component.empty(),
                    in.pilotTurn() > 0 ? Lang.tr("phase.manual.right")
                            : in.pilotTurn() < 0 ? Lang.tr("phase.manual.left") : Component.empty(),
                    (int) Math.toDegrees(st.track), (int) st.posY);
        } else {
            phase = Lang.tr("phase.hold", (int) Math.toDegrees(holdYaw), (int) holdAlt);
        }
        return out;
    }

    private Surfaces loiterHold(FlightInput in) {
        return loiter(in, new Surfaces(), loiterCx, loiterCz, loiterAlt);
    }

    private Surfaces guided(FlightInput in) {
        Surfaces out = new Surfaces();
        FlightInput.Waypoint target = in.guidedTarget();
        if (target == null) {
            out.newMode = ApMode.LOITER;
            return out;
        }
        if (onGround()) {
            phase = Lang.tr("phase.ground_takeoff");
            tkGuided = true;
            out.newMode = ApMode.TAKEOFF;
            return out;
        }
        if (!target.equals(guidedLeg)) {
            guidedLeg = target;
            prevWpX = st.posX;
            prevWpZ = st.posZ;
        }
        double dxH = target.x() - st.posX;
        double dzH = target.z() - st.posZ;
        double distH = Math.sqrt(dxH * dxH + dzH * dzH);
        out.dist = Math.sqrt(distH * distH + (target.y() - st.posY) * (target.y() - st.posY));
        double[] tp = tecs(target.y(), cruise);
        out.throttle = tp[0];
        cascade(out, l1Roll(prevWpX, prevWpZ, target.x(), target.z()), tp[1], true);
        phase = Lang.tr("phase.guided", (int) out.dist);
        boolean passed = (target.x() - prevWpX) * dxH + (target.z() - prevWpZ) * dzH < 0.0;
        if (distH < target.radius() || passed) {
            loiterCx = target.x();
            loiterCz = target.z();
            loiterAlt = target.y();
            loiterDir = 0;
            loiterGiven = true;
            out.newMode = ApMode.LOITER;
        }
        return out;
    }

    private Surfaces auto(FlightInput in) {
        Surfaces out = new Surfaces();
        comingRound = false;
        var wps = in.waypoints();
        boolean strikeLeg = in.oneWay() && !wps.isEmpty() && wpIndex >= wps.size() - 1;
        // on the ground take off first but not on the strike leg from an impact site
        if (!strikeLeg && onGround()) {
            phase = Lang.tr("phase.ground_takeoff");
            forceFirstWp = true;
            wpIndex = 0;
            if (!runRows(in, 0, out)) {
                tkResumeWp = 0;
                out.newMode = ApMode.TAKEOFF;
            }
            return out;
        }
        if (wps.isEmpty()) {
            phase = Lang.tr("phase.route_empty");
            double[] tp = tecs(holdAlt, cruise);
            out.throttle = tp[0];
            cascade(out, headingRoll(holdYaw), tp[1], true);
            return out;
        }
        if (wpIndex >= wps.size()) {
            wpIndex = 0;
            hasPrevWp = false;
        }
        if (in.endAction() != FlightInput.END_LOITER || in.oneWay()) {
            loiterActive = false;
        }
        if (loiterActive) {
            FlightInput.Waypoint last = wps.get(wps.size() - 1);
            return loiter(in, out, last.x(), last.z(), last.y());
        }
        if (!hasPrevWp) {
            prevWpX = st.posX;
            prevWpZ = st.posZ;
            hasPrevWp = true;
            approach.next();
        }
        if (runRows(in, wpIndex, out)) {
            return out;
        }
        if (in.oneWay() && !attackEngaged && wps.size() > 1 && wpIndex < wps.size() - 1
                && !strikeReattack) {
            FlightInput.Waypoint target = wps.get(wps.size() - 1);
            double txH = target.x() - st.posX;
            double tzH = target.z() - st.posZ;
            double targetDistH = Math.sqrt(txH * txH + tzH * tzH);
            double hExcess = Math.max(0.0, st.posY - target.y());
            double diveRadPlan = normalDiveRad(in);
            double vAttack = resolveAttackSpeed(in);
            double dDescend = hExcess / Math.max(Math.tan(diveRadPlan), 0.15);
            double decel = gains.decelIdle > 0.2 ? gains.decelIdle : 1.2;
            double dSlow = Math.max(0.0,
                    (st.speed * st.speed - vAttack * vAttack) / (2.0 * decel));
            double dNeed = dDescend + dSlow + 60.0;
            double c0x = wps.get(wpIndex).x() - st.posX;
            double c0z = wps.get(wpIndex).z() - st.posZ;
            double remaining = Math.sqrt(c0x * c0x + c0z * c0z);
            for (int i = wpIndex; i < wps.size() - 1; i++) {
                double sx = wps.get(i + 1).x() - wps.get(i).x();
                double sz = wps.get(i + 1).z() - wps.get(i).z();
                remaining += Math.sqrt(sx * sx + sz * sz);
            }
            if (remaining < dNeed) {
                attackEngaged = true;
                wpIndex = wps.size() - 1;
                prevWpX = st.posX;
                prevWpZ = st.posZ;
                hasPrevWp = true;
            }
        } else if (in.oneWay() && wpIndex >= wps.size() - 1) {
            attackEngaged = true;
        }

        FlightInput.Waypoint wp = wps.get(wpIndex);
        boolean lastWp = wpIndex == wps.size() - 1;
        double dxH = wp.x() - st.posX;
        double dzH = wp.z() - st.posZ;
        double distH = Math.sqrt(dxH * dxH + dzH * dzH);
        out.dist = Math.sqrt(distH * distH + (wp.y() - st.posY) * (wp.y() - st.posY));

        if (in.oneWay() && lastWp) {
            // no terrain floor on the final leg or it pulls up right before impact
            floorApply = false;
            // impact is when the speed collapses not a radius so the controls are held to the hit
            if (st.speed < 4.0) {
                phase = Lang.tr(strikeBestDist < 150.0 ? "phase.target_hit" : "phase.stopped");
                out.newMode = ApMode.OFF;
                return out;
            }
            if (dropFired && in.dropRadius() > 0.5 && out.dist > in.dropRadius() + 5.0) {
                phase = Lang.tr("phase.drop_done");
                out.newMode = ApMode.OFF;
                return out;
            }
            strikeBestDist = Math.min(strikeBestDist, out.dist);
            boolean opening = out.dist > strikeBestDist + Math.max(10.0, in.reattackDist());
            if (opening) {
                if (in.allowReattack()) {
                    strikeDive = false;
                    strikeEmergency = false;
                    strikeCruiseAlt = Double.NaN;
                    strikeReattack = true;
                    strikeBestDist = Double.MAX_VALUE;
                    strikeMinGamma = 0;
                }
                // re-attack not allowed so the dive keeps aiming at the target
            }

            if (strikeReattack) {
                phase = Lang.tr("phase.reattack", (int) distH);
                floorApply = true;
                double awayYaw = Math.atan2(st.posX - wp.x(), -(st.posZ - wp.z()));
                double[] tp = tecs(wp.y() + 90.0, cruise);
                out.throttle = tp[0];
                cascade(out, headingRoll(awayYaw), tp[1], true);
                if (distH > Math.max(450.0, st.speed * 8.0)) {
                    strikeReattack = false;
                    hasPrevWp = false;
                }
                return out;
            }

            double dy = wp.y() - st.posY;                       // positive when the target is above
            double gammaReq = Math.atan2(dy, Math.max(distH, 1.0));
            double vNow = Math.max(st.speed, 5.0);
            double gammaMax = terminalDiveCap(in);
            double gammaNormal = normalDiveRad(in);

            if (!strikeDive && (gammaReq < -gammaNormal * 0.5
                    || out.dist < Math.max(150.0, st.speed * 4.0))) {
                strikeDive = true;
            }
            if (strikeDive) {
                terminalPhase = true;
                floorApply = false;

                // emergency descent with a gap between on and off or it chatters
                if (gammaReq < -gammaNormal * EMERG_ON) {
                    strikeEmergency = true;
                } else if (gammaReq > -gammaNormal * EMERG_OFF) {
                    strikeEmergency = false;
                }
                // no emergency unless the target is below
                if (dy > -2.0) {
                    strikeEmergency = false;
                }

                double gammaCmd;
                if (strikeEmergency) {
                    gammaCmd = -gammaMax;
                } else {
                    gammaCmd = FlightState.clamp(gammaReq, -gammaNormal, climbCap(vNow));
                }
                // in the last 1.5 s with the target below the path may only steepen
                if (dy < 0.0 && out.dist < Math.max(40.0, st.speed * 1.5)) {
                    strikeMinGamma = Math.min(strikeMinGamma, gammaCmd);
                    gammaCmd = strikeMinGamma;
                } else {
                    strikeMinGamma = Math.min(0.0, gammaCmd);
                }
                // the nose rides above the path by the angle of attack so that is added
                double gammaMeas = st.speed > 4.0
                        ? Math.asin(FlightState.clamp(st.climbRate / st.speed, -1.0, 1.0))
                        : st.pitch;
                double aoaComp = FlightState.clamp(st.pitch - gammaMeas, 0.0, Math.toRadians(12));
                double aimPitch = FlightState.clamp(gammaCmd + aoaComp,
                        Math.toRadians(-85), Math.toRadians(45));
                // wings level in the endgame because a bank at dive speed is a climbing turn
                boolean endgame = out.dist < Math.max(60.0, st.speed * 2.0);
                double rollCmd = !endgame && st.groundSpeed > 6.0
                        ? l1Roll(prevWpX, prevWpZ, wp.x(), wp.z()) : 0.0;
                double vAttack = resolveAttackSpeed(in);
                double thr = FlightState.clamp(0.05 + (vAttack - st.speed) * 0.12, 0.05, 0.7);
                if (strikeEmergency) {
                    thr = 0.05;
                } else if (gammaReq > 0.0) {
                    thr = FlightState.clamp(thr + 0.45, 0.25, 1.0);
                }
                out.throttle = thr;
                cascade(out, rollCmd, aimPitch, true);
                phase = Lang.tr("phase.strike", (int) out.dist, String.format("%+d", (int) dy),
                        (int) Math.toDegrees(-gammaCmd),
                        strikeEmergency ? Lang.tr("phase.strike.emergency") : Component.empty());
                if (LOGGER.isDebugEnabled() && ++strikeLogTicks % 4 == 0) {
                    LOGGER.debug(String.format(
                            "dist=%.0f distH=%.0f dy=%.0f gReq=%.0f gCmd=%.0f gMax=%.0f emg=%b "
                                    + "pitch=%.0f elev=%.2f spd=%.0f thr=%.2f floor=%b",
                            out.dist, distH, dy, Math.toDegrees(gammaReq), Math.toDegrees(gammaCmd),
                            Math.toDegrees(gammaMax), strikeEmergency, Math.toDegrees(st.pitch),
                            out.elevator, st.speed, out.throttle, floorApply));
                }
                return out;
            }
            // before the dive a fixed height and cruise speed or it sinks to the ground far out
            if (Double.isNaN(strikeCruiseAlt)) {
                strikeCruiseAlt = Math.max(st.posY, wp.y() + 30.0);
            }
            double[] tpApp = tecs(strikeCruiseAlt, cruise);
            out.throttle = tpApp[0];
            cascade(out, l1Roll(prevWpX, prevWpZ, wp.x(), wp.z()), tpApp[1], true);
            phase = Lang.tr("phase.strike_approach", (int) out.dist, String.format("%+d", (int) dy),
                    (int) Math.toDegrees(-gammaReq));
            return out;
        }

        double[] tp = tecs(wp.y(), cruise);
        out.throttle = tp[0];
        // a point is left only from inside its radius
        boolean turning = approach.phase != 0;
        double routeRoll = approachBank(approach, st.posX, st.posZ, st.track, st.roll, st.groundSpeed, wp.x(), wp.z(),
                cornerRoom(), turnFit(), cornerRollRate(),
                speedAsked(cruise) * (st.speed > 1.0 ? FlightState.clamp(st.groundSpeed / st.speed, 0.3, 1.0) : 1.0));
        if (Double.isNaN(routeRoll)) {
            if (turning) {
                prevWpX = st.posX;
                prevWpZ = st.posZ;
                adaptor.legBegun();
            }
            routeRoll = l1Roll(prevWpX, prevWpZ, wp.x(), wp.z());
        }
        // coming round it may head away from the point for 20 s and a turn and a half
        comingTicks = approach.phase != 0 ? comingTicks + 1 : 0;
        comingRound = approach.phase != 0
                && comingTicks * DT < 20.0 + 1.5 * 2.0 * Math.PI * approach.radius / Math.max(st.groundSpeed, 3.0);
        cascade(out, routeRoll, tp[1], true);

        boolean reached = distH < wp.radius();
        if (!reached && approach.phase == 0 && (wp.x() - prevWpX) * dxH + (wp.z() - prevWpZ) * dzH < 0.0) {
            if (++approach.misses > POINT_TRIES) {
                reached = true;
            } else {
                approach.begin();
                comingTicks = 0;
            }
        }
        if (reached) {
            comingTicks = 0;
            prevWpX = wp.x();
            prevWpZ = wp.z();
            approach.next();
            if (in.oneWay()) {
                wpIndex = Math.min(wpIndex + 1, wps.size() - 1);
            } else if (lastWp) {
                runRows(in, wps.size(), out);
                switch (in.endAction()) {
                    case FlightInput.END_LOITER -> {
                        loiterActive = true;
                        loiterDir = 0;
                    }
                    case FlightInput.END_RTL -> {
                        if (in.runway() != null && in.runway().valid()) {
                            out.newMode = ApMode.LAND;
                        } else {
                            loiterActive = true;
                            loiterDir = 0;
                        }
                    }
                    default -> {
                        wpIndex = 0;
                        rowsLeg = -1;
                    }
                }
            } else {
                wpIndex++;
            }
        }
        if (loiterActive) {
            phase = Lang.tr("phase.route_done_loiter");
        } else if (out.newMode == ApMode.LAND) {
            phase = Lang.tr("phase.route_done_rtl");
        } else {
            phase = Lang.tr("phase.waypoint", wpIndex + 1, wps.size(), (int) out.dist);
        }
        return out;
    }

    // share of the bank room a turn to a point is flown at and the rest kept in hand
    private static final double CORNER_SHARE = 0.8;
    // rad/s the bank is ramped at since all at once puts the elevator on its stop
    private static final double CORNER_ROLL = Math.toRadians(30.0);
    // s of roll lag behind the command added to the time the wings take to level
    private static final double CORNER_LAG = 0.25;
    // radii from the turn's centre a point needs to begin a turn end a run on or keep turning
    private static final double TURN_REACH = 1.08, TURN_CLEAR = 1.22, TURN_HOLD = 1.02;
    private static final int POINT_TRIES = 2;

    /** How a route point is being come at */
    private static final class Approach {
        // 1 turning to it 2 running straight on until a turn reaches it 0 on the line to it
        int phase = 1;
        // +1 right and 0 before it is chosen
        int side;
        int ticks;
        int misses;
        double turned, track;
        double wide;
        double bank;
        int overTicks;
        double radius;

        void begin() {
            phase = 1;
            side = 0;
            ticks = 0;
            turned = 0.0;
        }

        void next() {
            begin();
            misses = 0;
            wide = 0.0;
        }

        Approach copy() {
            Approach a = new Approach();
            a.phase = phase;
            a.side = side;
            a.ticks = ticks;
            a.misses = misses;
            a.turned = turned;
            a.track = track;
            a.wide = wide;
            a.bank = bank;
            a.overTicks = overTicks;
            a.radius = radius;
            return a;
        }
    }

    private int comingTicks;
    private boolean comingRound;

    // rad bank room with the wings level as the map path begins its turns level
    private double roomLevel = Double.NaN;
    // rad least recent bank room rising PLAN_RISE a second so no turn is planned on a peak
    private double roomPlan = Double.NaN;
    private static final double PLAN_RISE = Math.toRadians(1.5);
    private double roomPlanOpen = Double.NaN;

    private final Approach approach = new Approach();

    private double cornerRoom() {
        return Math.min(Double.isNaN(roomPlan) ? bankRoom() : Math.min(bankRoom(), roomPlan), BANK_MAX);
    }

    private double cornerRollRate() {
        double ff = Math.abs(rollPid.ff);
        return Math.min(rollRateLimit, Double.isNaN(rollShownPerV) ? (ff > 0.05 ? Math.min(ROLL_RATE_MAX, 0.6 / ff) : ROLL_RATE_MAX)
                : Math.max(Math.toRadians(4.0), rollShownPerV * Math.max(st.speed, 4.0)));
    }

    // rad still turned through while the wings level so the line takes over that early
    private double cornerOut(double bank, double fit, double speed, double rollRate) {
        double levelling = Math.max(1.0 / Math.max(gains.attPRoll, 0.3), 0.5 * bank / Math.max(rollRate, Math.toRadians(2.0))) + CORNER_LAG;
        return FlightState.clamp(fit * G * Math.tan(bank) / Math.max(speed, 3.0) * levelling, Math.toRadians(3.0), Math.toRadians(45.0));
    }

    // bank that turns on to a point or NaN for the line to it and the map path uses it too
    private double approachBank(Approach a, double x, double z, double track, double roll, double speed, double tx, double tz,
            double room, double fit, double rollRate, double asked) {
        if (a.phase == 0) {
            return Double.NaN;
        }
        double off = FlightState.wrapAngle(Math.atan2(tx - x, -(tz - z)) - track);
        double share = CORNER_SHARE * Math.max(room, Math.toRadians(5.0));
        fit = Math.max(fit, 0.25);
        speed = Math.max(speed, 3.0);
        if (a.side == 0 || a.phase == 2) {
            a.side = off >= 0.0 ? 1 : -1;
            a.bank = share;
            a.overTicks = 0;
        } else {
            a.overTicks = share > 1.35 * a.bank ? a.overTicks + 1 : 0;
            if (a.overTicks > 30) {
                a.bank = share;
                a.overTicks = 0;
            }
        }
        double bank = a.bank;
        double left = a.side * off;
        if (left < -0.5) {
            left += 2.0 * Math.PI;
        }
        if (left < cornerOut(bank, fit, speed, rollRate)) {
            a.phase = 0;
            return Double.NaN;
        }
        double fast = Math.max(speed, bankedSpeed(asked, Math.cos(bank)));
        double radius = (1.0 + a.wide) * fast * fast / (G * Math.tan(bank) * fit);
        a.radius = radius;
        double coming = Math.max(0.0, bank - a.side * roll);
        double on = speed * (0.5 * coming / Math.min(CORNER_ROLL, Math.max(rollRate, Math.toRadians(2.0)))
                + (coming > Math.toRadians(3.0) ? CORNER_LAG : 0.0));
        double cx = x + on * Math.sin(track) + a.side * radius * Math.cos(track);
        double cz = z - on * Math.cos(track) + a.side * radius * Math.sin(track);
        boolean within = Math.hypot(tx - cx, tz - cz) < radius * (a.phase == 2 ? TURN_CLEAR : a.ticks > 0 ? TURN_HOLD : TURN_REACH);
        if (a.phase == 1 && a.ticks > 0) {
            // past a full turn the circle is wider than reckoned and the point inside it
            a.turned += a.side * FlightState.wrapAngle(track - a.track);
            if (a.turned > 2.0 * Math.PI + 0.6) {
                a.wide += 0.3;
                within = true;
            }
        }
        a.track = track;
        if (within) {
            a.phase = 2;
            a.ticks = 0;
            a.turned = 0.0;
            return 0.0;
        }
        if (a.phase == 2 || a.ticks == 0) {
            a.ticks = (int) (Math.max(0.0, a.side * roll) / (CORNER_ROLL * DT));
            a.turned = 0.0;
        }
        a.phase = 1;
        a.ticks++;
        return a.side * Math.min(bank, CORNER_ROLL * a.ticks * DT);
    }

    private boolean runRows(FlightInput in, int leg, Surfaces out) {
        if (leg != rowsLeg) {
            rowsLeg = leg;
            rowsDone = 0;
        }
        var rows = in.rowsBefore(leg);
        while (rowsDone < rows.size()) {
            FlightInput.Waypoint row = rows.get(rowsDone++);
            if (row.command() == FlightInput.CMD_OUTPUT) {
                if (firedOutputs.isEmpty()) {
                    firedOutputs = new ArrayList<>();
                }
                firedOutputs.add((int) row.y());
            } else if (row.command() == FlightInput.CMD_TAKEOFF && leg < in.waypoints().size()
                    && st.posY < row.y()) {
                tkPlanAlt = row.y();
                tkResumeWp = leg;
                out.newMode = ApMode.TAKEOFF;
                return true;
            }
        }
        return false;
    }

    private Surfaces loiter(FlightInput in, Surfaces out, double centreX, double centreZ, double centreY) {
        double radius = FlightState.clamp(in.loiterRadius(), 40.0, 1000.0);
        double dx = st.posX - centreX;
        double dz = st.posZ - centreZ;
        double d = Math.sqrt(dx * dx + dz * dz);
        double dy = centreY - st.posY;
        out.dist = Math.sqrt(d * d + dy * dy);
        if (loiterDir == 0) {
            loiterDir = loiterSide(st.posX, st.posZ, st.track, centreX, centreZ);
        }
        double[] tp = tecs(centreY, cruise);
        out.throttle = tp[0];
        cascade(out, orbitRoll(st.posX, st.posZ, st.track, st.groundSpeed, radius, loiterDir, centreX, centreZ),
                tp[1], true);
        phase = Lang.tr("phase.loiter", (int) radius, (int) d);
        return out;
    }

    private static int loiterSide(double x, double z, double track, double centreX, double centreZ) {
        double dx = x - centreX;
        double dz = z - centreZ;
        double ang = Math.sqrt(dx * dx + dz * dz) > 1.0 ? Math.atan2(dz, dx) : track;
        double hx = Math.sin(track);
        double hz = -Math.cos(track);
        return hx * -Math.sin(ang) + hz * Math.cos(ang) >= 0.0 ? 1 : -1;
    }

    private static double orbitRoll(double x, double z, double track, double speed, double radius, int dir,
            double centreX, double centreZ) {
        double dx = x - centreX;
        double dz = z - centreZ;
        double d = Math.sqrt(dx * dx + dz * dz);
        double ang = d > 1.0 ? Math.atan2(dz, dx) : track;
        double speedH = Math.max(speed, 3.0);
        double lead = Math.max(30.0, L1_PERIOD / Math.PI * speedH);
        double closeness = FlightState.clamp(radius / Math.max(d, 1.0), 0.0, 1.0);
        double delta = FlightState.clamp(lead / radius, 0.2, 1.4) * closeness;
        double tx = centreX + radius * Math.cos(ang + dir * delta);
        double tz = centreZ + radius * Math.sin(ang + dir * delta);
        return l1Roll(x, z, track, speed, x, z, tx, tz);
    }

    private static final double ROTATE_INCIDENCE = Math.toRadians(8.0);

    private int tkWait;
    private boolean tkBlind;
    private boolean tkStalled;

    private Surfaces takeoff(FlightInput in) {
        Surfaces out = new Surfaces();
        tkTicks++;
        double vRot = gains.tunedSpeed ? vMinNow * 1.2 : 9.0;
        if (!gains.tunedSpeed && lift.known()) {
            double carried = lift.speedFor(st.pressure, Math.min(incidenceLimit(), ROTATE_INCIDENCE), G);
            if (carried < 400.0) {
                vRot = 1.05 * carried;
            }
        }
        // blind under the lift fix full power and no rotation on speed unless it stops gaining
        if (tkBlind && !airborne && tkTicks > 60 && st.speed > 6.0 && filteredVdot < 0.6) {
            tkStalled = true;
        }
        boolean blindRoll = tkBlind && tkPhase == 0 && !tkStalled;
        double leave = Math.min(Math.max(cruise, vRot * 1.1) * 1.15, Math.max(vMaxNow * 0.9, vRot * 1.1));
        // rotated but still on the ground it leaves on speed alone three hundredths more a second
        tkWait = tkPhase == 1 && !airborne && st.speed > 0.9 * leave ? tkWait + 1 : tkPhase == 0 ? 0 : tkWait;
        leave *= 1.0 + 0.0015 * tkWait;
        if (st.law.square()) {
            leave *= 1.0 + 2.0E-5 * tkWait * tkWait;
        }
        double ahead = st.speed + Math.max(filteredVdot, 0.0) * 0.4;
        // under the lift fix an untuned aircraft that waits is not held to a guessed top speed
        boolean waiting = st.law.square() && !gains.tunedSpeed && tkWait > 20;
        out.throttle = Math.min(waiting ? 1.0 : speedCap(), FlightState.clamp((leave - ahead) / (0.15 * leave), 0.0, 1.0));
        if (st.law.square() && !airborne) {
            // on the ground and no longer gaining speed short of the leaving speed it gets full power
            double stalled = FlightState.clamp(1.5 - filteredVdot / 2.0, 0.0, 1.0);
            double shortOf = FlightState.clamp((0.97 * leave - st.speed) / (0.03 * leave), 0.0, 1.0);
            out.throttle = Math.max(out.throttle, Math.min(stalled, shortOf));
        }
        if (blindRoll) {
            out.throttle = 1.0;
        }
        if (tkPhase == 0) {
            phase = blindRoll ? Lang.tr("phase.takeoff_roll", (int) st.speed, "?")
                    : Lang.tr("phase.takeoff_roll", (int) st.speed, (int) vRot);
            if (tkTicks > 200 && st.speed < vRot * 0.5) {
                phase = Lang.tr("phase.takeoff_stuck", (int) st.speed);
            }
            double pDem = FlightState.clamp((0.0 - st.roll) * gains.attPRoll, -ROLL_RATE_MAX, ROLL_RATE_MAX);
            double qDem = FlightState.clamp((tkGroundPitch - st.pitch) * gains.attPPitch, -PITCH_RATE_MAX, PITCH_RATE_MAX);
            double rDem = FlightState.clamp(FlightState.wrapAngle(tkYaw - st.yaw), -0.5, 0.5) * 1.8;
            rawCascade(out, pDem, qDem, rDem, false);
            if (!blindRoll && st.speed >= vRot || st.climbRate > 1.5 || st.posY - tkStartAlt > 4.0) {
                tkPhase = 1;
            }
        } else {
            phase = Lang.tr("phase.takeoff_climb", (int) (st.posY - tkStartAlt));
            double target = Double.isNaN(tkPlanAlt)
                    ? tkStartAlt + Math.max(8.0, in.takeoffClimb())
                    : Math.max(tkPlanAlt, tkStartAlt + 8.0);
            floorApply = false;
            // a takeoff ending in a height hold is levelled at its height and handed over level
            boolean onwards = tkGuided || !in.waypoints().isEmpty();
            double[] tp = tecs(onwards ? target + 3.0 : target, cruise);
            if (airborne) {
                // climb at most 0.7 of the fastest the elevator holds so it can still push the nose down
                double fastest = fastestNow();
                double climbSpeed = Math.min(vMaxNow, Math.max(vRot * 1.1, 0.7 * fastest));
                if (st.law.square() && !gains.tunedSpeed && lift.known()) {
                    double level = lift.speedFor(st.pressure, 0.0, G);
                    if (level < 400.0) {
                        climbSpeed = Math.min(climbSpeed, Math.max(vRot * 1.1, 1.08 * level));
                    }
                }
                double over = (st.speed + Math.max(filteredVdot, 0.0) * 0.4 - climbSpeed) / (0.08 * climbSpeed);
                out.throttle = Math.min(tp[0], 1.0 - FlightState.clamp(over, 0.0, 1.0));
            }
            double pitchCmd = tp[1];
            if (st.posY - tkStartAlt < 8.0) {
                pitchCmd = Math.max(pitchCmd, tkGroundPitch + Math.toRadians(airborne ? 3.0 : 6.0));
            }
            if (st.law.square() && airborne && lift.known() && st.posY - tkStartAlt >= 8.0 && out.throttle > 0.97) {
                double carries = lift.speedFor(st.pressure, 0.0, G);
                if (carries < 400.0 && carries < 0.95 * vMaxNow) {
                    double levelNose = lift.incidenceFor(st.pressure, Math.max(st.speed, 3.0), G);
                    double share = FlightState.clamp((st.speed - 0.90 * carries) / (0.07 * carries), 0.0, 1.0);
                    pitchCmd = Math.min(pitchCmd, levelNose + share * Math.max(0.0, pitchCmd - levelNose));
                }
            }
            double clear = st.posY - tkStartAlt - 4.0;
            if (!airborne || clear < 12.0) {
                pitchCmd = Math.min(pitchCmd, tkGroundPitch + ROTATE_INCIDENCE + Math.toRadians(Math.max(0.0, clear)));
            }
            // no integrating while a blind run is on the ground or the loop winds up on the nose
            boolean off = !tkBlind || airborne || st.posY > tkStartAlt + 0.6 || tkStalled;
            cascade(out, headingRoll(tkYaw), pitchCmd, off);
            boolean climbed = onwards ? st.posY >= target
                    : st.posY >= target - 2.5 && st.climbRate < 1.5 || st.posY >= target + 10.0;
            if (climbed) {
                out.newMode = tkGuided ? ApMode.GUIDED
                        : in.waypoints().isEmpty() ? ApMode.FBWB : ApMode.AUTO;
            }
        }
        return out;
    }

    // m the position stands over the strip when parked until one is seen
    private static final double STAND_DEFAULT = 1.5;
    private int standTicks;
    private int standGuessTicks;
    private int landGroundTicks;
    private int landHeldTicks;
    private double landClimbWas = Double.NaN;
    private long landClimbTick = Long.MIN_VALUE;

    // the wheels met the ground if a sink stopped or reversed faster than a wing can
    private boolean touched() {
        if (!st.snapFresh) {
            return false;
        }
        // per tick since a late snapshot holds two ticks of what the wing did
        long ticks = landClimbTick == Long.MIN_VALUE ? 1L : Math.max(1L, st.snapTime() - landClimbTick);
        boolean blow = !Double.isNaN(landClimbWas) && landClimbWas < -0.2
                && (st.climbRate - landClimbWas) / ticks > 0.35 && ticks <= 3
                && st.posY - lastIn.runway().alt() < standHeight() + 10.0;
        landClimbWas = st.climbRate;
        landClimbTick = st.snapTime();
        return blow;
    }

    // Learns how high the position stands over the strip's height while parked on or near it
    private void watchStand(FlightInput in) {
        FlightInput.Runway rw = in.runway();
        if (rw == null || !rw.valid() || Math.abs(st.climbRate) > 0.2) {
            standTicks = 0;
            return;
        }
        double dirX = rw.endX() - rw.startX();
        double dirZ = rw.endZ() - rw.startZ();
        double len = Math.sqrt(dirX * dirX + dirZ * dirZ);
        dirX /= len;
        dirZ /= len;
        double along = (st.posX - rw.startX()) * dirX + (st.posZ - rw.startZ()) * dirZ;
        double across = Math.abs((st.posX - rw.startX()) * (-dirZ) + (st.posZ - rw.startZ()) * dirX);
        double stand = st.posY - rw.alt();
        boolean onStrip = along > -150.0 && along < len + 150.0 && across < 60.0 && stand > -3.0 && stand < 20.0;
        if (st.law.square()) {
            // wider under the lift fix as a run often starts past the clicked ends
            onStrip = along > -600.0 && along < len + 600.0 && across < 150.0 && stand > -3.0 && stand < 20.0;
        }
        if (st.law.square() && !onStrip && Double.isNaN(gains.standHeight) && stand >= STAND_DEFAULT && stand < 12.0) {
            double px = FlightState.clamp(along, 0.0, len);
            double nearX = rw.startX() + dirX * px - st.posX;
            double nearZ = rw.startZ() + dirZ * px - st.posZ;
            if (nearX * nearX + nearZ * nearZ < 3000.0 * 3000.0 && ++standGuessTicks > 20) {
                gains.standHeight = stand;
                gainsDirty = true;
            }
        } else {
            standGuessTicks = 0;
        }
        standTicks = onStrip ? standTicks + 1 : 0;
        if (standTicks > 20 && (Double.isNaN(gains.standHeight) || Math.abs(gains.standHeight - stand) > 0.2)) {
            gains.standHeight = stand;
            gainsDirty = true;
        }
    }

    private double landFlareAlt;
    private double landHDem = Double.NaN;

    // s from asking less sink to sinking less
    private static final double ROUND_OUT_LAG = 2.5;
    // most lift over the weight at the wing's limit the flare speed may have
    private static final double FLARE_LIFT_ROOM = 1.34;
    private static final double FLARE_LIFT_LEAST = 1.15;

    private boolean landRounded() {
        return st.law.square() && lift.known() && thrustNow() > 0.3;
    }

    // Follows the line down no faster than the wing can stop the sink in the height left
    private double roundOut(double line, double aglNow) {
        double wheels = Math.max(0.0, aglNow - STAND_DEFAULT);
        double v = Math.max(st.speed, 3.0);
        double stop = FlightState.clamp(0.45 * (lift.force(st.pressure, v, incidenceLimit()) - G), 0.4, 0.3 * G);
        double room = Math.max(wheels - 0.4, 0.0);
        double most = -stop * ROUND_OUT_LAG + Math.sqrt(stop * stop * ROUND_OUT_LAG * ROUND_OUT_LAG + 2.0 * stop * room) + 0.5;
        if (Double.isNaN(landHDem) || landHDem > st.posY + 12.0 || landHDem < st.posY - 12.0) {
            landHDem = Math.max(line, st.posY);
        }
        double before = landHDem;
        // from the aircraft when it is under the demand or that holds it off the strip
        landHDem = Math.max(line, Math.min(landHDem, st.posY + 0.5) - most * DT);
        landHDem = Math.min(landHDem, Math.max(line, before));
        double rate = (landHDem - before) / DT;
        if (rate < -0.02) {
            pendingRampHdot = Math.max(rate, -most);
        }
        pendingSinkLimit = most + 0.3;
        return landHDem;
    }

    private boolean landedUnasked(double sToGo, double approach, double asked) {
        boolean stopped = sToGo < 0.3 * approach && Math.abs(st.climbRate) < 0.1 && st.posY > asked + 0.4
                && Math.abs(st.q) < Math.toRadians(3.0) && st.posY - lastIn.runway().alt() < standHeight() + 6.0;
        int enough = 15;
        if (st.law.square()) {
            if (!Double.isNaN(gains.standHeight)) {
                stopped &= Math.abs(st.posY - lastIn.runway().alt() - gains.standHeight) < 1.0;
            } else {
                stopped &= Math.abs(st.climbRate) < 0.04;
                enough = 40;
            }
            if (lift.known() && st.speed > 4.0) {
                double short_ = G * Math.cos(st.pitch - st.aoa) - lift.force(st.pressure, st.speed, st.aoa) * Math.cos(st.roll);
                boolean held = sToGo < 0.3 * approach && short_ > 1.1 && Math.abs(st.climbRate) < 0.15
                        && st.posY - lastIn.runway().alt() < standHeight() + 3.0;
                landHeldTicks = held ? landHeldTicks + 1 : 0;
                if (landHeldTicks > 12) {
                    return true;
                }
            }
        }
        landGroundTicks = stopped ? landGroundTicks + 1 : 0;
        return landGroundTicks > enough;
    }

    private double standHeight() {
        return Double.isNaN(gains.standHeight) ? STAND_DEFAULT : gains.standHeight;
    }

    private void standSeen() {
        double stand = st.posY - lastIn.runway().alt();
        if (st.law.square() && stand > -3.0 && stand < 20.0
                && (Double.isNaN(gains.standHeight) || Math.abs(gains.standHeight - stand) > 1.0)) {
            gains.standHeight = stand;
            gainsDirty = true;
        }
    }

    private double landFinal = Double.NaN;

    // kept for the whole landing so the slope does not move under the aircraft
    private double approachLength(FlightInput in) {
        double set = Math.max(120.0, in.approachDist());
        if (!st.law.square()) {
            return set;
        }
        if (Double.isNaN(landFinal) || lastMode != ApMode.LAND) {
            double v = Math.max(vMinNow * st.law.speedForLoad(CRUISE_LIFT_ROOM_SQUARE), 8.0);
            double sink = Math.max(Math.min(gains.sinkMax, v * Math.sin(PLANNED_DESCENT)), 0.5);
            double needed = 55.0 * v / (0.85 * sink);
            if (lastMode != ApMode.LAND) {
                return Math.max(set, needed);
            }
            landFinal = Math.max(set, needed);
        }
        return Math.max(set, landFinal);
    }

    // touchdown where the wing lifts the weight 2 deg over the ground pitch so it stays down
    private double touchSpeed() {
        double sits = lift.speedFor(st.pressure, tkGroundPitch + Math.toRadians(2.0), G);
        return Math.max(FlightState.clamp(sits, vMinNow * st.law.speedForLoad(FLARE_LIFT_LEAST),
                vMinNow * st.law.speedForLoad(FLARE_LIFT_ROOM)), 8.0);
    }

    private Surfaces land(FlightInput in) {
        Surfaces out = new Surfaces();
        FlightInput.Runway rw = in.runway();
        landRouteLeft = -1.0;
        if (rw == null || !rw.valid()) {
            phase = Lang.tr("phase.no_runway");
            double[] tp = tecs(holdAlt, cruise);
            out.throttle = tp[0];
            cascade(out, headingRoll(holdYaw), tp[1], true);
            return out;
        }
        double dirX = rw.endX() - rw.startX();
        double dirZ = rw.endZ() - rw.startZ();
        double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
        dirX /= dirLen;
        dirZ /= dirLen;
        double rwYaw = Math.atan2(dirX, -dirZ);
        double approach = approachLength(in);
        double entryX = rw.startX() - dirX * approach;
        double entryZ = rw.startZ() - dirZ * approach;
        double vApproach = Math.max(vMinNow * st.law.speedForLoad(st.law.square() ? CRUISE_LIFT_ROOM_SQUARE : 1.3), 8.0);
        // m to the threshold along the approach positive before it
        double sToGo = (rw.startX() - st.posX) * dirX + (rw.startZ() - st.posZ) * dirZ;
        double crossTrack = Math.abs((st.posX - rw.startX()) * (-dirZ) + (st.posZ - rw.startZ()) * dirX);
        // heights below as if the position stood STAND_DEFAULT over the wheels
        double stand = standHeight();
        double sit = stand - STAND_DEFAULT;
        double aglNow = st.posY - rw.alt() - sit;
        if (landPhase != 1 && landPhase != 2) {
            landGroundTicks = 0;
            landHeldTicks = 0;
            landClimbWas = Double.NaN;
            landClimbTick = Long.MIN_VALUE;
        }
        boolean touched = st.law.square() && (landPhase == 1 || landPhase == 2) && touched();

        switch (landPhase) {
            case 0 -> {
                if (!landPlanned) {
                    planLandingPattern(dirX, dirZ, entryX, entryZ);
                }
                boolean patternLeg = landPtIndex < landPtCount;
                double tx = patternLeg ? landPts[landPtIndex][0] : entryX;
                double tz = patternLeg ? landPts[landPtIndex][1] : entryZ;
                double ex = tx - st.posX;
                double ez = tz - st.posZ;
                double dist = Math.sqrt(ex * ex + ez * ez);
                out.dist = dist;
                landRouteLeft = dist + approach;
                if (patternLeg) {
                    double fromX = tx;
                    double fromZ = tz;
                    for (int i = landPtIndex + 1; i <= landPtCount; i++) {
                        double toX = i < landPtCount ? landPts[i][0] : entryX;
                        double toZ = i < landPtCount ? landPts[i][1] : entryZ;
                        landRouteLeft += Math.hypot(toX - fromX, toZ - fromZ);
                        fromX = toX;
                        fromZ = toZ;
                    }
                }
                phase = patternLeg
                        ? Lang.tr("phase.pattern", landPtIndex + 1, landPtCount, (int) dist)
                        : Lang.tr("phase.pattern_entry", (int) dist);
                double[] tp = tecs(rw.alt() + 55.0, cruise);
                out.throttle = tp[0];
                cascade(out, l1Roll(landLegX, landLegZ, tx, tz), tp[1], true);
                // corners taken a turn radius early so it rolls out aligned on the next leg
                boolean passed = patternLeg
                        && (tx - landLegX) * ex + (tz - landLegZ) * ez < 0.0;
                double capture = patternLeg ? Math.max(45.0, landRadius * 0.95) : 45.0;
                if (dist < capture || passed) {
                    if (patternLeg) {
                        landLegX = tx;
                        landLegZ = tz;
                        landPtIndex++;
                        if (landPtIndex >= landPtCount) {
                            landPhase = 1;
                        }
                    } else {
                        landPhase = 1;
                    }
                }
            }
            case 1 -> {
                floorApply = false;                        // the strip may sit below the terrain floor
                out.dist = Math.max(sToGo, 0);
                landRouteLeft = out.dist;
                phase = Lang.tr("phase.glideslope", (int) Math.max(sToGo, 0));
                double slope = Math.atan2(55.0, approach);
                // capped at the entry height as the box hands over a little before the entry
                double hDem = Math.min(rw.alt() + 57.0,
                        rw.alt() + sit + 2.0 + Math.max(0.0, sToGo) * Math.tan(slope));
                boolean rounded = landRounded();
                if (rounded) {
                    // a metre and a half higher as it sinks all the way and may run a metre under
                    hDem = Math.min(rw.alt() + 57.0, hDem + 1.5);
                    // the corner from level to the slope flown as a curve half before it and half after
                    double tan = Math.tan(slope);
                    double corner = (55.0 - sit - 1.5) / tan;
                    double vNow = Math.max(st.groundSpeed, 3.0);
                    double push = FlightState.clamp(0.5 * (G - lift.force(st.pressure, Math.max(st.speed, 3.0),
                            Math.max(incidenceFloor(), PATH_LOW_INCIDENCE))), 0.3, 1.2);
                    double half = Math.min(Math.max(1.5 * vNow, 0.5 * vNow * vNow * tan / push), 0.45 * corner);
                    double past = corner - sToGo;
                    if (Math.abs(past) < half) {
                        hDem = Math.min(hDem, rw.alt() + 57.0 - tan * (past + half) * (past + half) / (4.0 * half));
                    }
                    hDem = roundOut(hDem, aglNow);
                } else if (sToGo > 0.0 && hDem < rw.alt() + 56.9) {
                    // on the slope the loop is told the demand moves or it trails it by three seconds
                    pendingRampHdot = -st.groundSpeed * Math.tan(slope);
                }
                double vSlope = vApproach;
                if (rounded) {
                    // the speed comes off between 20 m up and 8 not in the flare where the lift is needed
                    double high = FlightState.clamp((aglNow - 8.0) / 12.0, 0.0, 1.0);
                    double vTouch = touchSpeed();
                    vSlope = vTouch + (vApproach - vTouch) * high;
                }
                double[] tp = tecs(hDem, vSlope);
                out.throttle = tp[0];
                boolean unstable = sToGo < 120.0
                        && (aglNow > (hDem - rw.alt() - sit) + 30.0 || crossTrack > 35.0);
                // committed past the far end hold the runway heading or L1 turns back to the end point
                boolean pastEnd = !in.allowGoAround() && sToGo < -dirLen;
                cascade(out, pastEnd ? headingRoll(rwYaw)
                        : l1Roll(entryX, entryZ, rw.endX(), rw.endZ()), tp[1], true);
                if (unstable && in.allowGoAround()) {
                    landPhase = 0;
                    landPlanned = false;
                } else if (unstable) {
                    double high = aglNow - (hDem - rw.alt() - sit);
                    phase = high > 30.0
                            ? Lang.tr("phase.committed_high", (int) high)
                            : Lang.tr("phase.committed_offset", (int) crossTrack);
                }
                if (aglNow < 4.5) {
                    landPhase = 2;
                    landFlareAlt = rounded ? landHDem : st.posY;
                }
                if (landedUnasked(sToGo, approach, hDem) || touched && sToGo < 0.3 * approach) {
                    landPhase = 3;
                    standSeen();
                }
            }
            case 2 -> {
                landRouteLeft = 0.0;
                phase = Lang.tr("phase.flare");
                if (st.law.square() && lift.known() && thrustNow() > 0.3) {
                    // under the lift fix the flare keeps power since without it speed and lift go at once
                    landHDem = landFlareAlt;
                    // asked on down past the strip so the demand sinks under it until it lands
                    landFlareAlt = roundOut(rw.alt() + sit + 1.5 - 4.0, aglNow);
                    floorApply = false;
                    double[] tp = tecs(landFlareAlt, touchSpeed());
                    out.throttle = tp[0];
                    // low down no more than 2 deg nose down of how it stands so it lands on its wheels
                    double low = FlightState.clamp((aglNow - STAND_DEFAULT - 0.5) / 1.5, 0.0, 1.0);
                    double floor = tkGroundPitch - Math.toRadians(2.0) - low * Math.toRadians(12.0);
                    cascade(out, headingRoll(rwYaw), Math.max(tp[1], floor), true);
                    if (aglNow < 1.75 && st.climbRate > -1.5) {
                        landPhase = 3;
                    } else if (landedUnasked(sToGo, approach, landFlareAlt) || touched) {
                        landPhase = 3;
                        standSeen();
                    }
                } else {
                    out.throttle = 0.05;
                    cascade(out, headingRoll(rwYaw), Math.toRadians(3.5), false);
                    if (st.climbRate > -0.8 && aglNow < 2.0 || landedUnasked(sToGo, approach, rw.alt() + sit)) {
                        landPhase = 3;
                    }
                }
            }
            default -> {
                landRouteLeft = 0.0;
                phase = Lang.tr("phase.rollout", (int) st.speed);
                out.throttle = 0.0;
                double pDem = FlightState.clamp((0.0 - st.roll) * gains.attPRoll, -ROLL_RATE_MAX, ROLL_RATE_MAX);
                double qDem = FlightState.clamp((Math.toRadians(-2) - st.pitch) * gains.attPPitch,
                        -PITCH_RATE_MAX, PITCH_RATE_MAX);
                double rDem = FlightState.clamp(FlightState.wrapAngle(rwYaw - st.yaw), -0.5, 0.5) * 1.8;
                rawCascade(out, pDem, qDem, rDem, false);
                if (st.speed < 2.5) {
                    out.newMode = ApMode.OFF;
                }
            }
        }
        return out;
    }

    private void planLandingPattern(double dirX, double dirZ, double entryX, double entryZ) {
        landRadius = patternRadius();
        landPtCount = patternCorners(landPts, st.posX, st.posZ, landRadius, dirX, dirZ, entryX, entryZ);
        landPtIndex = 0;
        landLegX = st.posX;
        landLegZ = st.posZ;
        landPlanned = true;
    }

    private double patternRadius() {
        double v = Math.max(gains.cruise, vMinNow * 1.3);
        double r;
        if (gains.turnRadius > 5.0 && gains.turnSpeed > 3.0) {
            double k = v / gains.turnSpeed;
            r = gains.turnRadius * k * k;
        } else {
            r = v * v / (G * Math.tan(PATTERN_BANK));
        }
        if (st.law.square() && airborne) {
            double allowed = Math.max(0.9 * bankRoom(), Math.toRadians(5.0));
            if (allowed < PATTERN_BANK) {
                r = Math.max(r, v * v / (G * Math.tan(allowed)));
            }
        }
        return FlightState.clamp(r * 1.35, 40.0, st.law.square() ? 1200.0 : 800.0);   // margin for L1 lag and wind-up time
    }

    private static int patternCorners(double[][] pts, double x, double z, double r,
            double dirX, double dirZ, double entryX, double entryZ) {
        double margin = Math.max(50.0, r * 0.5);

        double eyX = -dirZ;
        double eyZ = dirX;
        double px = (x - entryX) * dirX + (z - entryZ) * dirZ;
        double py = (x - entryX) * eyX + (z - entryZ) * eyZ;
        double side = py >= 0.0 ? 1.0 : -1.0;

        double[][] corners;                                // along the runway and to its right
        if (px < -r && Math.abs(py) <= -px) {
            corners = new double[0][];
        } else if (px < -r) {
            corners = new double[][] {{-r, side * (2.0 * r + margin)}, {-r, 0.0}};
        } else {
            double offset = 2.0 * r + margin;
            corners = new double[][] {{Math.max(px, 0.0), side * offset}, {-r, side * offset}, {-r, 0.0}};
        }
        for (int i = 0; i < corners.length; i++) {
            pts[i][0] = entryX + dirX * corners[i][0] + eyX * corners[i][1];
            pts[i][1] = entryZ + dirZ * corners[i][0] + eyZ * corners[i][1];
        }
        return corners.length;
    }

    private double tuneFloor() {
        double base = Double.isNaN(tuneBaseAlt) ? st.posY : tuneBaseAlt;
        return Double.isNaN(curFloor) ? base - TUNE_BLIND_FLOOR : curFloor;
    }

    private boolean tuneVerifyRequested;
    private double tuneVSeen;

    private Surfaces autotune(FlightInput in) {
        Surfaces out = new Surfaces();
        // a measure request while autotune runs gets no enterMode so it restarts here
        if (in.verifyOnly() && !tuneVerifyRequested) {
            tuneVerifyRequested = true;
            tune.reset();
            tune.beginVerifyOnly();
            lastTunePhase = -1;
            verifyEpoch = -1;
            routeFrozen = false;
            routeStep = 0.0;
            tuneResuming = false;
        } else if (!in.verifyOnly()) {
            tuneVerifyRequested = false;
        }
        if (Double.isNaN(tuneBaseAlt)) {
            double floorNow = Double.isNaN(curFloor) ? st.posY - TUNE_BLIND_FLOOR : curFloor;
            tuneBaseAlt = Math.max(in.tuneAlt() > 1.0 ? in.tuneAlt() : st.posY, floorNow + TUNE_MARGIN);
            holdAlt = tuneBaseAlt;
            tuneClimbIn = st.posY < tuneBaseAlt - 10.0;
        }
        double floor = tuneFloor();
        boolean stuckLow = st.posY < tuneBaseAlt - 12.0 && lastThrottleOut > 0.97 && st.climbRate < 0.6
                && Math.abs(st.roll) < Math.toRadians(10.0);
        tuneLowTicks = stuckLow ? tuneLowTicks + 1 : 0;
        if (tuneLowTicks > 300 && st.posY > floor + TUNE_MARGIN * 0.5) {
            tune.note(Lang.tr("tune.alt_lowered", Lang.num("%.0f", tuneBaseAlt), Lang.num("%.0f", st.posY + 2.0)));
            tuneBaseAlt = st.posY + 2.0;
            holdAlt = tuneBaseAlt;
            tuneLowTicks = 0;
        }
        // on all its power and up elevator it is at its ceiling so it comes down 20 m
        boolean corner = !tuneEnvelopeSet && !tuneClimbIn && (envStep == 0 || !tuneRatesSet)
                && lastThrottleOut > 0.95 && elevBase > BOOST_ON && st.climbRate < 1.0
                && Math.abs(st.roll) < Math.toRadians(10.0);
        tuneCornerTicks = corner ? tuneCornerTicks + 1 : 0;
        if (tuneCornerTicks > 100 && tuneBaseAlt - 20.0 > floor + TUNE_MARGIN * 0.5) {
            tune.note(Lang.tr("tune.alt_lowered", Lang.num("%.0f", tuneBaseAlt), Lang.num("%.0f", tuneBaseAlt - 20.0)));
            tuneBaseAlt -= 20.0;
            holdAlt = tuneBaseAlt;
            tuneCornerTicks = 0;
            envTick = 0;
            envQuiet = 0;
        }
        tune.setTurnOnPower(st.law.square());
        tune.setFloor(floor + 12.0);
        tune.setHoldAlt(tuneBaseAlt);
        tune.setStaticGyro(in.gyroRollStatic(), in.gyroPitchStatic());
        tune.setEmittedGyroPitch(gyroPitchSig);
        // only the start of a protection episode restarts the phase
        boolean protEdge = protTripped && !protPrevTripped;
        protPrevTripped = protTripped;
        protTripped = false;
        if (protEdge) {
            tune.protectionTripped();
        }
        if (!Double.isNaN(curFloor) && curFloor > tuneBaseAlt - TUNE_MARGIN * 0.5) {
            double raised = curFloor + TUNE_MARGIN;
            tune.note(Lang.tr("tune.terrain_raised", Lang.num("%.0f", tuneBaseAlt),
                    Lang.num("%.0f", raised), Lang.num("%.0f", curFloor)));
            tuneBaseAlt = raised;
            holdAlt = tuneBaseAlt;
            tuneClimbIn = true;
            tune.suspend();
            // a scored flight in progress is dropped and its route built again at the new datum
            verifyEpoch = -1;
        }
        if (st.posY < floor) {
            // a scored flight that sinks to the floor is booked as failed before the climb
            if (tuneVerifyActive) {
                finishVerify(true);
            }
            // back up to the working height not just over the floor or it sinks through again
            tuneClimbIn = true;
            tune.suspend();
        }
        // steady speed only since a pull-out is fast and level for a moment
        if (Math.abs(st.roll) < Math.toRadians(10) && st.climbRate > -1.0 && Math.abs(filteredVdot) < 0.8) {
            tuneVSeen = Math.max(tuneVSeen, st.speed);
        }
        if (tuneClimbIn) {
            if (st.posY < tuneBaseAlt - 10.0) {
                out.throttle = 1.0;
                double climbOut = st.speed > vMinNow * 1.05 ? Math.toRadians(12) : Math.toRadians(2);
                // integrating or an out-of-trim airframe never reaches the climb attitude
                cascade(out, 0.0, climbOut, true);
                phase = Lang.tr("phase.tune_climb_in", Lang.num("%.0f", tuneBaseAlt), Lang.num("%.0f", st.posY));
                return out;
            }
            tuneClimbIn = false;
            holdAlt = tuneBaseAlt;
        }
        boolean ours = (in.gyroMode() == FlightInput.GYRO_NONE || in.gyroMode() == FlightInput.GYRO_STATIC)
                && !tune.isVerifyOnly();
        if (ours) {
            if (!tuneRatesSet && stirControls(out)) {
                return out;
            }
            if (tuneDeadAxis != 0) {
                out.newMode = ApMode.FBWB;
                return out;
            }
            if (!tuneEnvelopeSet && readWing(out)) {
                return out;
            }
            if (!tuneEnvelopeSet) {
                if (measureEnvelope(in, out)) {
                    return out;
                }
                double roomNow = bankRoom();
                tuneBankFree = roomNow > Math.toRadians(33.0);
                tune.setTurnBank(roomNow - Math.toRadians(3.0));
                tune.envelopeFromCore(in.gyroMode());
            }
        } else if (tune.inRatePhases()) {
            if (stirControls(out)) {
                return out;
            }
            tune.ratesFromIdentification();
        }
        if (!tuneBankFree) {
            tune.turnRoom(bankRoom());
        }
        AutotuneMachine.TuneCmd cmd = tune.step(st, gains, DT, in.gyroMode());
        tuneExpectsSlow = cmd.expectSlow;
        // a new phase or a restart of one starts free of the last one's wind-up
        if (tune.phaseIndex() != lastTunePhase || tune.restartCount() != lastTuneRestart) {
            // the first keeps the rate loops' climb-out trim
            boolean first = lastTunePhase < 0;
            lastTunePhase = tune.phaseIndex();
            lastTuneRestart = tune.restartCount();
            if (!first) {
                // reset to the level-flight trim or a nose-heavy airframe dives at each start
                rollPid.reset(tune.levelTrim(0) * gains.rollSign);
                pitchPid.reset(tune.levelTrimKnown(1) ? tune.levelTrim(1) * gains.pitchSign : gains.elevTrim);
                balanceOn = false;
                yawPid.reset(tune.levelTrim(2) * gains.yawSign);
            }
            throttleInt = 0;
            pitchInt = 0;
        }
        tuneGyroRoll = cmd.gyroRoll;
        tuneGyroPitch = cmd.gyroPitch;
        bankLimitOff = cmd.freeBank && tuneBankFree;
        tuneVerifyActive = cmd.verifying;
        if (cmd.gainsChanged) {
            gainsDirty = true;
        }
        if (cmd.verifying) {
            return flyVerify(in);
        }
        double pitchCmd;
        double vTune = cruise;
        if (in.cruiseOverride() <= 1.0 && !gains.tunedSpeed && !tune.cruiseMeasured() && tuneVSeen > 5.0) {
            vTune = Math.max(cruise, tuneVSeen * 0.78);
        }
        double[] tp = tecs(Double.isNaN(cmd.altDem) ? holdAlt : cmd.altDem, vTune);
        pitchCmd = Double.isNaN(cmd.pitchCmd) ? tp[1] : cmd.pitchCmd;
        out.throttle = Double.isNaN(cmd.throttle) ? tp[0] : cmd.throttle;
        // set before the cascade so the PIDs of taken axes do not integrate
        tuneOverrideMask = (Double.isNaN(cmd.aileron) ? 0 : 1)
                | (Double.isNaN(cmd.elevator) ? 0 : 2)
                | (Double.isNaN(cmd.rudder) ? 0 : 4);
        cascade(out, cmd.rollCmd, pitchCmd, true);
        // the cascade's surfaces before any override as the datum the twitches step from
        tune.setCascadeSurfaces(out.aileron, out.elevator, out.rudder);
        tune.setRateDemands(lastPDem, lastQDem, lastRDem);
        tune.setPitchCommand(pitchCmd);
        // slewed and written back so the cascade resumes from where the surface is
        if (!Double.isNaN(cmd.aileron)) {
            out.aileron = lastAil = slewTo(lastAil, cmd.aileron, TUNE_SLEW);
        }
        if (!Double.isNaN(cmd.elevator)) {
            out.elevator = lastElev = slewTo(lastElev, cmd.elevator, TUNE_SLEW);
        }
        if (!Double.isNaN(cmd.rudder)) {
            out.rudder = lastRud = slewTo(lastRud, cmd.rudder, TUNE_SLEW);
        }
        // the machine scores the surface it got not the one it asked for
        tune.setAppliedSurfaces(out.aileron, out.elevator, out.rudder);
        tune.setLastThrottle(out.throttle);
        phase = cmd.label;
        if (cmd.done) {
            out.newMode = ApMode.FBWB;
        }
        return out;
    }

    // stir sizes as shares of the throw and the timing in ticks
    private static final double[] STIR_STEP = {0.15, 0.3, 0.5};
    private static final int STIR_HALF = 6, STIR_REST = 20, STIR_ROUNDS = 3;
    private boolean tuneRatesSet;
    private int stirTick, stirRound;
    private int tuneDeadAxis;
    // most rudder the stir uses and least roll that counts in rad/s² per whole rudder
    private static final double RUDDER_STIR = 0.6, RUDDER_ROLL_LEAST = 0.1;
    private final double[] rudLine = new double[8];
    private int rudHead;
    private double rudRollSum, rudYawSum, rudSqSum, stirPWas = Double.NaN, stirRWas = Double.NaN;
    private double rudSideSum, rudSideSq, stirTrackWas = Double.NaN;
    private int stirGap;

    private boolean stirControls(Surfaces out) {
        double[] tp = tecs(holdAlt, cruise);
        out.throttle = tp[0];
        cascade(out, 0.0, tp[1], true);
        tune.setCascadeSurfaces(out.aileron, out.elevator, out.rudder);
        int doublet = 2 * STIR_HALF + STIR_REST;
        int perRound = 3 * STIR_STEP.length * doublet;
        boolean calm = Math.abs(st.roll) < Math.toRadians(25) && Math.abs(st.pitch - tp[1]) < Math.toRadians(12);
        if (stirTick == 0 && !calm) {
            phase = Lang.tr("phase.tune_stir", stirRound + 1, STIR_ROUNDS);
            tune.setAppliedSurfaces(out.aileron, out.elevator, out.rudder);
            tune.observeFlight(st);
            return true;
        }
        int slot = stirTick / doublet;
        int within = stirTick % doublet;
        int axis = slot % 3;
        double step = STIR_STEP[Math.min(slot / 3, STIR_STEP.length - 1)] * (1.0 + 0.5 * stirRound);
        if ((axis == 0 ? gains.rollIdB : axis == 1 ? gains.pitchIdB : gains.yawIdB) != 0.0) {
            // an axis that has shown itself is not stirred harder for one that has not
            step = STIR_STEP[Math.min(slot / 3, STIR_STEP.length - 1)];
        }
        double offset = within < STIR_HALF ? step : within < 2 * STIR_HALF ? -step : 0.0;
        if (axis == 0) {
            out.aileron = FlightState.clamp(out.aileron + offset, -1.0, 1.0);
        } else if (axis == 1) {
            out.elevator = FlightState.clamp(out.elevator + offset, -1.0, 1.0);
        } else {
            out.rudder = FlightState.clamp(out.rudder + FlightState.clamp(1.6 * offset, -RUDDER_STIR, RUDDER_STIR), -1.0, 1.0);
        }
        {
            // roll and yaw read against the rudder step four ticks back since a surface lags
            rudLine[rudHead] = axis == 2 ? FlightState.clamp(1.6 * offset, -RUDDER_STIR, RUDDER_STIR) : 0.0;
            double then = rudLine[(rudHead + rudLine.length - 4) % rudLine.length];
            rudHead = (rudHead + 1) % rudLine.length;
            if (st.snapFresh && !Double.isNaN(stirPWas) && Math.abs(then) > 0.05) {
                rudRollSum += then * (st.p - stirPWas) / DT;
                rudYawSum += then * (st.r - stirRWas) / DT;
                rudSqSum += then * then;
            }
            double soon = rudLine[(rudHead + rudLine.length - 4) % rudLine.length];   // the step of three ticks before
            stirGap++;
            if (st.snapFresh) {
                if (!Double.isNaN(stirTrackWas) && Math.abs(soon) > 0.05 && st.groundSpeed > 6.0) {
                    double sideways = st.groundSpeed * FlightState.wrapAngle(st.track - stirTrackWas) / (stirGap * DT)
                            - G * Math.tan(FlightState.clamp(st.roll, -1.0, 1.0));
                    rudSideSum += soon * sideways;
                    rudSideSq += soon * soon;
                }
                stirTrackWas = st.track;
                stirGap = 0;
            }
            if (st.snapFresh) {
                stirPWas = st.p;
                stirRWas = st.r;
            }
        }
        phase = Lang.tr("phase.tune_stir", stirRound + 1, STIR_ROUNDS);
        tune.setAppliedSurfaces(out.aileron, out.elevator, out.rudder);
        tune.observeFlight(st);
        if (++stirTick < perRound) {
            return true;
        }
        stirTick = 0;
        stirRound++;
        boolean have = gains.rollIdB != 0.0 && gains.pitchIdB != 0.0 && gains.yawIdB != 0.0;
        if (!have && stirRound < STIR_ROUNDS) {
            return true;
        }
        if (rudSqSum > 0.5) {
            double rolls = Math.abs(rudRollSum / rudSqSum);
            double yaws = Math.abs(rudYawSum / rudSqSum);
            gains.rudRoll = Math.min(rolls / Math.max(yaws, 0.02), rolls < RUDDER_ROLL_LEAST ? RUDDER_ROLLS : 99.0);
            gainsDirty = true;
        }
        writeIdentified();
        if (st.law.square() && rudSideSq > 0.5) {
            // share of a 25 degree turn the rudder's side push takes back as the loop settles
            double pull = G * Math.tan(Math.toRadians(25.0));
            double rate = pull / Math.max(st.groundSpeed, 3.0);
            double whole = Math.abs(rudSideSum / rudSideSq);
            double share = 0.0;
            for (int i = 0; i < 12; i++) {
                share = whole * Math.min(1.0, (Math.abs(gains.yawFf) + Math.abs(gains.yawP) * share) * rate) / pull;
            }
            gains.rudSide = Math.min(share, 9.0);
            gainsDirty = true;
        }
        if (!Double.isNaN(gains.rudRoll) && gains.rudRoll > RUDDER_ROLLS) {
            tune.note(Lang.tr("tune.rudder_out", Lang.num("%.1f", gains.rudRoll)));
        } else if (st.law.square() && gains.rudSide > RUDDER_SIDE) {
            tune.note(Lang.tr("tune.rudder_side", Lang.num("%.0f", 100.0 * Math.min(gains.rudSide, 1.0))));
        }
        if (gains.rollIdB == 0.0 || gains.pitchIdB == 0.0) {
            tuneDeadAxis = gains.rollIdB == 0.0 ? 1 : 2;
            tune.note(Lang.tr("tune.axis_dead", tuneDeadAxis));
        }
        return false;
    }

    private int wingTick;

    private boolean readWing(Surfaces out) {
        if (!st.law.square() || lift.shown() || wingTick > 360) {
            return false;
        }
        wingTick++;
        double bank = Math.min(Math.toRadians(30.0), lateralRoom());
        double side = wingTick < 150 ? 1.0 : wingTick < 300 ? -1.0 : 0.0;
        double[] tp = tecs(holdAlt, cruise);
        out.throttle = tp[0];
        bankLimitOff = true;                               // the bank is the measurement so only the ailerons' limit holds it
        cascade(out, side * bank, tp[1], true);
        tune.setCascadeSurfaces(out.aileron, out.elevator, out.rudder);
        tune.setAppliedSurfaces(out.aileron, out.elevator, out.rudder);
        tune.observeFlight(st);
        phase = Lang.tr("phase.tune_wing");
        return true;
    }

    private boolean tuneEnvelopeSet;
    private boolean envVmaxAuth;
    // tick the energy is read from when a climb or glide test ends early
    private static final int ENV_EARLY = 6;
    private double envSpeed0, envEarly;
    private int envStep, envTick, envCount, envQuiet;
    private double envSum, envPitchSum, envVmax, envClimb, envClimbPitch, envSink, envSinkPitch, envSlow, envSlowAoa,
            envDemand, envAlphaWas;
    private int cruiseSettled;

    private boolean measureEnvelope(FlightInput in, Surfaces out) {
        envTick++;
        tuneExpectsSlow = true;                           // the stage flies to the edges on purpose
        double[] tp;
        switch (envStep) {
            case 0, 3, 5 -> {
                // envStep 0 cruise 1 climb 2 glide 4 top speed 6 slowest and 3 5 7 back to cruise
                tp = tecs(holdAlt, cruise);
                out.throttle = tp[0];
                cascade(out, 0.0, tp[1], true);
                phase = Lang.tr("phase.tune_speed", envStep == 0 ? 1 : envStep == 3 ? 4 : 5, 5);
                boolean there = Math.abs(st.posY - holdAlt) < 5.0 && Math.abs(st.climbRate) < 1.0
                        && Math.abs(st.speed - cruise) < 0.07 * cruise && Math.abs(filteredVdot) < 0.4;
                if (envStep == 0) {
                    adaptCruise(in, ApMode.FBWB, out.throttle, true);
                    if (envTick < 100 || (cruiseSettled < 2 && envTick < 1200)) {
                        return true;
                    }
                } else {
                    envQuiet = there ? envQuiet + 1 : 0;
                    if (envQuiet < 40 && envTick < 1200) {
                        return true;
                    }
                }
                if (envStep == 5) {
                    envDemand = cruise;
                    envAlphaWas = gains.alphaMax;
                    gains.alphaMax = Math.toRadians(26.0); // the limit is what is being looked for
                }
                envNext();
            }
            case 1, 2 -> {
                boolean climb = envStep == 1;
                tecsPitchMode = 2;
                tp = tecs(st.posY, cruise);
                out.throttle = climb ? 1.0 : 0.0;
                cascade(out, 0.0, tp[1], true);
                phase = Lang.tr("phase.tune_speed", climb ? 2 : 3, 5);
                double energy = G * st.posY + 0.5 * st.speed * st.speed;
                if (envTick == 1) {
                    envSpeed0 = st.speed;
                }
                if (envTick == ENV_EARLY) {
                    envEarly = energy;
                }
                if (envTick == 30) {
                    envSum = energy;
                }
                if (envTick > 90) {
                    envPitchSum += st.pitch;
                    envCount++;
                }
                // under the lift fix an idle glide bleeds speed fast so a tenth gone is enough
                boolean going = st.law.square() && !climb && envTick >= ENV_EARLY + 6 && st.speed < 0.9 * envSpeed0;
                if (envTick < 130 && !going) {
                    return true;
                }
                int from = envTick > 50 ? 30 : ENV_EARLY;
                double rate = (energy - (envTick > 50 ? envSum : envEarly)) / (G * (envTick - from) * DT);
                double pitch = envCount > 0 ? envPitchSum / envCount : st.pitch;
                if (climb) {
                    envClimb = rate;
                    envClimbPitch = pitch;
                } else {
                    envSink = -rate;
                    envSinkPitch = pitch;
                }
                envNext();
            }
            case 4 -> {
                tecsPitchMode = 1;
                tp = tecs(holdAlt, cruise);
                out.throttle = 1.0;
                cascade(out, 0.0, tp[1], true);
                phase = Lang.tr("phase.tune_speed", 4, 5);
                // stricter under the lift fix since weak engines gain the last speed slowly
                envQuiet = Math.abs(filteredVdot) < (st.law.square() ? 0.05 : 0.12) && Math.abs(st.climbRate) < 1.2 ? envQuiet + 1 : 0;
                if (envTick < 100 || (envQuiet < 60 && envTick < 900)) {
                    return true;
                }
                envVmax = st.speed;
                envVmaxAuth = elevBase < -0.7;
                envNext();
            }
            case 6 -> {
                envDemand = Math.max(envDemand - 0.3 * DT, 3.0);
                gains.vMin = Math.min(gains.vMin, 0.6 * envDemand);
                tp = tecs(holdAlt, envDemand);
                out.throttle = tp[0];
                cascade(out, 0.0, tp[1], true);
                phase = Lang.tr("phase.tune_speed", 5, 5);
                boolean elevatorOut = elevBase > 0.85;
                boolean powerOut = out.throttle > 0.97 && st.climbRate < -0.8 && st.posY < holdAlt - 3.0;
                boolean incidenceOut = st.aoa > Math.toRadians(22.0);
                boolean attitudeOut = Math.abs(st.roll) > Math.toRadians(25.0);
                envQuiet = elevatorOut || powerOut || incidenceOut || attitudeOut ? envQuiet + 1 : 0;
                if (envQuiet < 15 && envDemand > 3.5 && envTick < 2400) {
                    return true;
                }
                envSlow = st.speed;
                envSlowAoa = aoaBase;
                envSlowElev = powerOut || incidenceOut || attitudeOut ? Double.NaN : elevBase;
                gains.alphaMax = envAlphaWas;
                writeEnvelope();
                envNext();
            }
            default -> {
                tp = tecs(holdAlt, cruise);
                out.throttle = tp[0];
                cascade(out, 0.0, tp[1], true);
                phase = Lang.tr("phase.tune_speed", 5, 5);
                // settled five seconds since the bank room is asked the moment this ends
                boolean back = st.speed > 0.95 * cruise && Math.abs(st.climbRate) < 1.5 && Math.abs(st.posY - holdAlt) < 6.0;
                envQuiet = back ? envQuiet + 1 : 0;
                if (envQuiet < 100 && envTick < 700) {
                    return true;
                }
                tuneExpectsSlow = false;
                tuneEnvelopeSet = true;
                return false;
            }
        }
        return true;
    }

    private double envSlowElev = Double.NaN;

    private void envNext() {
        envStep++;
        envTick = 0;
        envCount = 0;
        envQuiet = 0;
        envSum = 0.0;
        envPitchSum = 0.0;
    }

    private void writeEnvelope() {
        // the slow flight held the elevator on its stop on purpose so no speed is owed
        authBoost = 0.0;
        boostTicks = 0;
        double cruiseNow = gains.cruise;
        // a top speed the elevator set is an edge so the limit stands inside it
        gains.vMax = Math.max(envVmax * (envVmaxAuth ? 0.9 : 1.0), cruiseNow * 1.05);
        gains.vMin = FlightState.clamp(envSlow * st.law.speedForLoad(1.12), 0.3 * cruiseNow, (st.law.square() ? 0.92 : 0.85) * cruiseNow);
        gains.cruise = FlightState.clamp(cruiseNow, gains.cruiseFloor(), gains.vMax * 0.95);
        gains.climbMax = Math.max(1.0, envClimb * 0.9);
        gains.sinkMax = Math.max(1.5, envSink * 0.9);
        gains.climbPitch = envClimbPitch;
        gains.sinkPitch = envSinkPitch;
        double reach = envSlowAoa - Math.toRadians(1.0);
        boolean modelled = elevatorKnown();
        if (!Double.isNaN(envSlowElev) && envSlowElev > BOOST_OFF) {
            // when the elevator ended it the wing had more so its limit goes past where it flew
            reach = modelled ? Math.max(envSlowAoa + Math.toRadians(1.0), Math.toRadians(18.0))
                    : envSlowAoa + Math.toRadians(1.0);
        }
        gains.alphaMax = FlightState.clamp(reach, Math.toRadians(6.0), Math.toRadians(22.0));
        if (lift.known()) {
            double limit = gains.alphaMax - Math.toRadians(1.0);
            double roomy;
            if (st.law.square()) {
                // the elevator's limit moves with the speed so it is asked at the answer
                roomy = lift.speedFor(st.pressure, limit, liftRoom() * G);
                for (int i = 0; i < 4 && squareTrim() && roomy < 400.0; i++) {
                    roomy = lift.speedFor(st.pressure, Math.min(limit, trimId.incidenceAt(roomy, ELEV_REACH, elevTravel)),
                            liftRoom() * G);
                }
            } else {
                double cost = incidenceCost();
                double zero = incidenceZero();
                if (cost > 0.5 && !Double.isNaN(zero)) {
                    limit = Math.min(limit, zero + ELEV_REACH / cost);
                }
                roomy = lift.speedFor(st.pressure, limit, CRUISE_LIFT_ROOM * G);
            }
            if (roomy < 400.0) {
                // the cruise rises for room no further than the engines hold at CRUISE_THR_HIGH
                double held = cruiseNow;
                if (gains.vMax > cruiseNow && gains.trimThrottle < CRUISE_THR_HIGH) {
                    held = cruiseNow + (CRUISE_THR_HIGH - gains.trimThrottle) / (1.0 - gains.trimThrottle) * (gains.vMax - cruiseNow);
                }
                double top = Math.max(gains.cruiseFloor(), Math.min(gains.vMax * 0.93, Math.max(held, cruiseNow)));
                gains.cruise = FlightState.clamp(Math.max(gains.cruise, Math.min(roomy, top)), gains.cruiseFloor(), Math.max(gains.cruiseFloor(), gains.vMax * 0.93));
            }
        }
        if (st.law.square() && lift.known()) {
            double carries = lift.speedFor(st.pressure, 0.0, G);
            if (carries < 400.0 && 1.03 * carries < 0.95 * gains.vMax && carries < 1.25 * gains.cruise) {
                gains.cruise = Math.max(gains.cruise, 1.03 * carries);
            }
        }
        gains.cruiseSeen = true;
        gains.envPress = st.pressure;
        gains.vMaxAuth = envVmaxAuth;
        gains.sanitize();
        gainsDirty = true;
        tune.note(Lang.tr("tune.envelope", Lang.num("%.1f", gains.vMin), Lang.num("%.1f", gains.cruise),
                Lang.num("%.1f", gains.vMax), Lang.num("%.1f", gains.climbMax), Lang.num("%.1f", gains.sinkMax),
                Lang.num("%.2f", gains.trimThrottle), Lang.num("%.1f", Math.toDegrees(gains.trimPitch)),
                Lang.num("%.0f", Math.toDegrees(gains.alphaMax))));
    }

    private void writeIdentified() {
        double pv = controlPv();
        double[] roll = identifiedGains(0, pv);
        double[] pitch = identifiedGains(1, pv);
        if (roll != null) {
            gains.rollFf = roll[0];
            gains.rollP = roll[1];
            gains.rollI = roll[2];
            gains.rollD = roll[3];
            gains.rollFfRef = roll[0];
            gains.rollSign = Math.signum(gains.rollIdB);
            gains.attPRoll = 0.68 * FlightState.clamp(0.42 / (identDelay[0] * DT + 0.04), 1.0, RATE_CROSSOVER);
            tune.note(Lang.tr("tune.ident.axis", 1, Lang.num("%.3f", gains.rollIdB), Lang.num("%.1f", gains.rollIdA),
                    Lang.num("%.1f", identDelay[0]), Lang.num("%.2f", roll[0]), Lang.num("%.2f", roll[1]),
                    Lang.num("%.2f", roll[2])));
        } else {
            tune.note(Lang.tr("tune.ident.none", 1));
        }
        if (pitch != null) {
            gains.pitchFf = pitch[0];
            gains.pitchP = pitch[1];
            gains.pitchI = pitch[2];
            gains.pitchD = pitch[3];
            gains.pitchFfRef = pitch[0];
            gains.pitchSign = Math.signum(gains.pitchIdB);
            gains.attPPitch = 0.6 * FlightState.clamp(0.42 / (identDelay[1] * DT + 0.04), 1.0, RATE_CROSSOVER);
            tune.note(Lang.tr("tune.ident.axis", 2, Lang.num("%.3f", gains.pitchIdB), Lang.num("%.1f", gains.pitchIdA),
                    Lang.num("%.1f", identDelay[1]), Lang.num("%.2f", pitch[0]), Lang.num("%.2f", pitch[1]),
                    Lang.num("%.2f", pitch[2])));
        } else {
            tune.note(Lang.tr("tune.ident.none", 2));
        }
        double[] yaw = identifiedGains(2, pv);
        if (yaw != null) {
            gains.yawFf = Math.min(yaw[0], 4.0);
            gains.yawP = Math.min(yaw[1], 3.0);
            gains.yawI = Math.min(yaw[2], 1.5);
            gains.yawD = yaw[3];
            gains.yawFfRef = gains.yawFf;
            gains.yawSign = Math.signum(gains.yawIdB);
            tune.note(Lang.tr("tune.ident.axis", 3, Lang.num("%.3f", gains.yawIdB), Lang.num("%.1f", gains.yawIdA),
                    Lang.num("%.1f", identDelay[2]), Lang.num("%.2f", gains.yawFf), Lang.num("%.2f", gains.yawP),
                    Lang.num("%.2f", gains.yawI)));
        } else {
            tune.note(Lang.tr("tune.ident.none", 3));
        }
        gains.identSpeed = st.speed;
        gains.identPress = st.pressure;
        gains.sanitize();
        tuneRatesSet = true;
        gainsDirty = true;
    }

    private Surfaces flyVerify(FlightInput in) {
        Surfaces out = new Surfaces();
        if (verifyEpoch != tune.verifyEpoch()) {
            buildVerifyRoute();
            verifyEpoch = tune.verifyEpoch();
        }
        if (verifyCount <= 0) {
            finishVerify(true);
            return out;
        }
        verifyTicks++;
        double tx = verifyPts[verifyIndex][0];
        double tz = verifyPts[verifyIndex][1];
        double talt = verifyPts[verifyIndex][2];
        double px = verifyPrevX;
        double pz = verifyPrevZ;
        double palt = verifyPrevAlt;

        double abx = tx - px;
        double abz = tz - pz;
        double len2 = abx * abx + abz * abz;
        double frac = len2 > 1.0
                ? FlightState.clamp(((st.posX - px) * abx + (st.posZ - pz) * abz) / len2, 0.0, 1.0)
                : 1.0;
        double demandAlt = palt + (talt - palt) * frac;
        double legLen = Math.sqrt(len2);
        pendingRampHdot = legLen > 1.0 ? (talt - palt) / legLen * st.groundSpeed : 0.0;

        double[] tp = tecs(demandAlt, cruise);
        out.throttle = tp[0];
        cascade(out, l1Roll(px, pz, tx, tz), tp[1], true);

        if (verifyIndex >= 1) {                                  // leg 0 settles and is not scored
            // distance to the route not the leg's line so corners add no floor to the score
            double cross = Math.min(segDist(px, pz, tx, tz),
                    segDist(verifyPrevPrevX, verifyPrevPrevZ, px, pz));
            // scored against the flyable height since TECS lifts the demand to the floor
            double scoreAlt = floorApply && !Double.isNaN(curFloor)
                    ? Math.max(demandAlt, curFloor) : demandAlt;
            double vErr = Math.abs(st.posY - scoreAlt);
            verifyLatSq += cross * cross;
            verifyVertSq += vErr * vErr;
            verifySlipSum += Math.abs(st.sideslip);
            verifyScoreCount++;

            if (Math.abs(out.aileron) >= 0.95) {
                vAilSat++;
            }
            if (Math.abs(out.elevator) >= 0.95) {
                vElevSat++;
            }
            if (Math.abs(out.rudder) >= 0.95) {
                vRudSat++;
            }
            // physics yaw rate not track differences and only near PATTERN_BANK
            if (Math.abs(Math.abs(st.roll) - PATTERN_BANK) < Math.toRadians(8)
                    && st.groundSpeed > 3.0 && st.snapFresh) {
                double rate = Math.abs(st.yawRateWorld);
                if (rate > 0.02 && rate < Math.toRadians(60)) {
                    vTurnRadiusSum += st.groundSpeed / rate;
                    vTurnSpeedSum += st.groundSpeed;
                    vTurnSinkSum += Math.max(0.0, -st.climbRate);
                    vTurnSamples++;
                }
            } else if (Math.abs(st.roll) <= Math.toRadians(15)) {
                vSpeedSum += st.speed;
                vSpeedCount++;
            }
            vMaxSpeed = Math.max(vMaxSpeed, st.speed);
            // climb and sink as a mean of wings-level samples where the ramp asks for them
            boolean wingsLevel = Math.abs(st.roll) < Math.toRadians(12);
            double rampRate = (talt - palt);
            if (wingsLevel && rampRate > 5.0 && out.throttle > 0.9) {
                vClimbSeen += st.climbRate;
                vClimbCount++;
                vClimbMeasured = true;
            }
            if (wingsLevel && rampRate < -5.0 && out.throttle < 0.2) {
                vSinkSeen += -st.climbRate;
                vSinkCount++;
                vSinkMeasured = true;
            }
        }

        double dxH = tx - st.posX;
        double dzH = tz - st.posZ;
        double distH = Math.sqrt(dxH * dxH + dzH * dzH);
        out.dist = distH;
        // closest pass of each point and of the previous one which often comes after capture
        noteMiss(verifyIndex, distH, Math.abs(st.posY - talt));
        if (verifyIndex >= 1) {
            double qx = verifyPts[verifyIndex - 1][0] - st.posX;
            double qz = verifyPts[verifyIndex - 1][1] - st.posZ;
            noteMiss(verifyIndex - 1, Math.sqrt(qx * qx + qz * qz),
                    Math.abs(st.posY - verifyPts[verifyIndex - 1][2]));
        }
        boolean passed = abx * dxH + abz * dzH < 0.0;
        // the turn starts a radius and 0.8 s early and the cap keeps it from skipping legs
        double capture = Math.min(0.3 * Math.max(routeLeg, 260.0),
                Math.max(35.0, (routeRadius > 5.0 ? routeRadius : 60.0) + 0.8 * Math.max(6.0, gains.cruise)));
        if (distH < capture || passed) {
            // order matters so the leg being left becomes the previous-previous one
            verifyPrevPrevX = verifyPrevX;
            verifyPrevPrevZ = verifyPrevZ;
            verifyPrevX = tx;
            verifyPrevZ = tz;
            verifyPrevAlt = talt;
            verifyIndex++;
            if (verifyIndex >= verifyCount) {
                finishVerify(false);
                return out;
            }
        }
        if (verifyTicks > verifyTickCap || st.posY < tuneFloor()) {
            finishVerify(true);
            return out;
        }
        phase = Lang.tr("phase.verify", tune.iteration() + 1, verifyIndex + 1, verifyCount, (int) distH);
        return out;
    }

    private void noteMiss(int index, double horizontal, double vertical) {
        if (index < 0 || index >= verifyMinDist.length) {
            return;
        }
        if (horizontal < verifyMinDist[index]) {
            verifyMinDist[index] = horizontal;
            verifyMinVert[index] = vertical;
        }
    }

    private double segDist(double ax, double az, double bx, double bz) {
        double dx = bx - ax;
        double dz = bz - az;
        double len2 = dx * dx + dz * dz;
        if (len2 < 1.0) {
            return Math.hypot(st.posX - ax, st.posZ - az);
        }
        double t = FlightState.clamp(((st.posX - ax) * dx + (st.posZ - az) * dz) / len2, 0.0, 1.0);
        return Math.hypot(st.posX - (ax + dx * t), st.posZ - (az + dz * t));
    }

    private void finishVerify(boolean penalty) {
        AutotuneMachine.VerifyReport rep = new AutotuneMachine.VerifyReport();
        rep.latRms = verifyScoreCount > 0 ? Math.sqrt(verifyLatSq / verifyScoreCount) : 200.0;
        rep.vertRms = verifyScoreCount > 0 ? Math.sqrt(verifyVertSq / verifyScoreCount) : 200.0;
        rep.slipRms = verifyScoreCount > 0 ? verifySlipSum / verifyScoreCount : 1.0;
        if (penalty) {
            rep.latRms += 500.0;
            rep.vertRms += 500.0;
            rep.penalty = true;
        }
        if (vTurnSamples > 0) {
            rep.turnRadius = vTurnRadiusSum / vTurnSamples;
            rep.turnSpeed = vTurnSpeedSum / vTurnSamples;
            rep.bankSink = vTurnSinkSum / vTurnSamples;
            rep.turnSamples = vTurnSamples;
        }
        rep.climbAchieved = vClimbCount > 0 ? vClimbSeen / vClimbCount : 0.0;
        rep.sinkAchieved = vSinkCount > 0 ? vSinkSeen / vSinkCount : 0.0;
        rep.climbMeasured = vClimbMeasured;
        rep.sinkMeasured = vSinkMeasured;
        rep.cruiseAchieved = vSpeedCount > 0 ? vSpeedSum / vSpeedCount : 0.0;
        rep.maxSpeed = vMaxSpeed;
        int scored = Math.max(1, verifyScoreCount);
        rep.ailSat = (double) vAilSat / scored;
        rep.elevSat = (double) vElevSat / scored;
        rep.rudSat = (double) vRudSat / scored;
        int points = Math.max(0, Math.min(verifyCount, verifyMinDist.length));
        rep.pointMiss = java.util.Arrays.copyOf(verifyMinDist, points);
        rep.pointMissV = java.util.Arrays.copyOf(verifyMinVert, points);
        // only captured points of a finished route and a miss over half a leg is unflyable
        double worst = 0.0;
        int worstAt = -1;
        int captured = penalty ? 0 : Math.min(verifyIndex, points);
        for (int i = 1; i < captured; i++) {
            if (Double.isFinite(rep.pointMiss[i]) && rep.pointMiss[i] > worst) {
                worst = rep.pointMiss[i];
                worstAt = i;
            }
        }
        if (worstAt > 0 && worst > verifyLegLen * 0.5) {
            rep.unflyable = true;
            rep.unflyableWhy = Lang.tr("tune.unflyable.point", worstAt + 1, Lang.num("%.0f", worst),
                    Lang.num("%.0f", verifyLegLen));
        } else if (!penalty && rep.ailSat > 0.5) {
            rep.unflyable = true;
            rep.unflyableWhy = Lang.tr("tune.unflyable.ailerons", Lang.num("%.0f", rep.ailSat * 100.0));
        }
        rep.legLen = verifyLegLen;
        rep.turnRadiusPlanned = routeRadius;
        tune.verifyComplete(rep);
    }

    public Component pollTuneNote() {
        return tune.pollNote();
    }

    private void buildVerifyRoute() {
        double bx = st.posX;
        double bz = st.posZ;
        if (Double.isNaN(tuneBaseAlt)) {
            tuneBaseAlt = st.posY;
        }
        // the datum not st.posY so a flight that ended high comes back down to it
        double ba = tuneBaseAlt;
        double fx = Math.sin(st.yaw);
        double fz = -Math.cos(st.yaw);
        double ext = Math.min(900.0, Math.abs(st.posY - ba) * 12.0);

        if (!routeFrozen) {
            routeRadius = FlightState.clamp(gains.turnRadius > 5.0 ? gains.turnRadius : 90.0,
                    40.0, 600.0);
            routeLeg = Math.min(2400.0, Math.max(Math.max(260.0, routeRadius * 6.0), 22.0 * Math.max(6.0, gains.cruise)));
            routeDir = tune.turnDirection();
            routeFrozen = true;
        }
        double radius = routeRadius;
        double leg = routeLeg;
        verifyLegLen = leg;
        double speed = Math.max(6.0, gains.cruise);
        // one step for climbs and descents sized off the weaker of the two
        if (routeStep <= 0.0) {
            routeStep = FlightState.clamp(
                    Math.min(gains.climbMax, gains.sinkMax) * 0.6 * (leg / speed), 16.0, 80.0);
            // the step stays below where the cruise would reach 0.93 of the top speed
            if (gains.envPress > 0.05 && gains.vMax > 1.0 && st.pressureSlope < -1.0E-5) {
                double share = Math.min(1.0, gains.cruise / (0.93 * gains.vMax));
                double thinnest = gains.envPress * (st.law.square() ? share * share : share);
                double top = st.posY + Math.log(Math.max(thinnest, 1.0E-3) / st.pressure) / st.pressureSlope;
                routeStep = Math.max(8.0, Math.min(routeStep, top - ba));
            }
        }
        double step = routeStep;

        // turn degrees right positive then leg length and end height above the datum
        int dir = routeDir;
        double[][] plan = dir == 0 ? new double[][] {
                {0, Math.max(260.0, radius * 2.0) + ext, 0},
                {0, leg, step},
                {90, leg, step},
                {-90, leg, 0},
                {90, leg, step},
                {-90, leg, 0},
                {90, leg, step},
        } : new double[][] {
                {0, Math.max(260.0, radius * 2.0) + ext, 0},
                {0, leg, step},
                {90.0 * dir, leg, step},
                {90.0 * dir, leg, 0},
                {0, leg, step},
                {90.0 * dir, leg, 0},
                {90.0 * dir, leg, step},
        };
        verifyCount = plan.length;
        double hx = fx;
        double hz = fz;
        double px = bx;
        double pz = bz;
        double runLen = 0.0;
        for (int i = 0; i < plan.length; i++) {
            double turn = Math.toRadians(plan[i][0]);
            if (turn != 0.0) {
                double cos = Math.cos(turn);
                double sin = Math.sin(turn);
                double nx = hx * cos - hz * sin;
                double nz = hx * sin + hz * cos;
                hx = nx;
                hz = nz;
            }
            px += hx * plan[i][1];
            pz += hz * plan[i][1];
            runLen += plan[i][1] + Math.abs(turn) * radius;
            verifyPts[i][0] = px;
            verifyPts[i][1] = pz;
            verifyPts[i][2] = ba + plan[i][2];
        }
        verifyTickCap = (int) FlightState.clamp(runLen / speed * 20.0 * 2.2, 1800.0, 9000.0);
        verifyPrevX = bx;
        verifyPrevZ = bz;
        verifyPrevPrevX = bx;
        verifyPrevPrevZ = bz;
        verifyPrevAlt = st.posY;                 // the settle ramp starts where the aircraft is
        verifyIndex = 0;
        verifyTicks = 0;
        verifyLatSq = 0;
        verifyVertSq = 0;
        verifySlipSum = 0;
        verifyScoreCount = 0;
        java.util.Arrays.fill(verifyMinDist, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(verifyMinVert, Double.POSITIVE_INFINITY);
        vTurnRadiusSum = 0;
        vTurnSpeedSum = 0;
        vTurnSinkSum = 0;
        vTurnSamples = 0;
        vClimbSeen = 0;
        vSinkSeen = 0;
        vClimbCount = 0;
        vSinkCount = 0;
        vClimbMeasured = false;
        vSinkMeasured = false;
        vSpeedSum = 0;
        vSpeedCount = 0;
        vMaxSpeed = 0;
        vAilSat = 0;
        vElevSat = 0;
        vRudSat = 0;
    }

    // the path ahead

    private static final int PATH_TICKS = 400;
    private static final int PATH_POINT_TICKS = 5;
    // m/s²
    private static final double PATH_ACCEL = 1.5;
    private static final double[] NO_PATH = new double[0];

    private int turnQuiet;

    private int bankCutTicks;

    private void watchTurn() {
        double bank = Math.abs(st.roll);
        if (bank < Math.toRadians(12) || bank > Math.toRadians(60) || st.groundSpeed < 6.0 || !st.snapFresh) {
            return;
        }
        {
            // a second of quiet roll first since the yaw lags a roll into the bank
            turnQuiet = Math.abs(st.p) < Math.toRadians(3.0) ? turnQuiet + 1 : 0;
            if (turnQuiet < 20) {
                return;
            }
            if (Double.isNaN(turnFit)) {
                turnFit = turnFit();
            }
        }
        double ideal = G * Math.tan(st.roll) / st.groundSpeed;
        double seen = FlightState.clamp(st.yawRateWorld / ideal, 0.25, 1.5);
        turnFit = Double.isNaN(turnFit) ? seen : turnFit + (seen - turnFit) * 0.02;
    }

    // Returns the share of the ideal turn rate seen in flight else the tune's circle else 1
    private double turnFit() {
        if (!Double.isNaN(turnFit)) {
            return turnFit;
        }
        if (gains.turnRadius > 5.0 && gains.turnSpeed > 3.0) {
            // against the bank that circle was flown at
            double ideal = gains.turnSpeed * gains.turnSpeed / (G * Math.tan(gains.turnBank > 0.0 ? gains.turnBank : PATTERN_BANK));
            if (gains.turnBank <= 0.0) {
                // no bank written down so thirty degrees is a guess not believed far
                return FlightState.clamp(ideal / gains.turnRadius, 0.7, 1.2);
            }
            return FlightState.clamp(ideal / gains.turnRadius, 0.25, 1.5);
        }
        return 1.0;
    }

    // Returns x z pairs every PATH_POINT_TICKS or empty when nothing steers
    public double[] predictPath() {
        if (lastIn == null) {
            return NO_PATH;
        }
        PathProbe probe = new PathProbe(lastIn);
        if (!probe.steering) {
            return NO_PATH;
        }
        double[] path = new double[(PATH_TICKS / PATH_POINT_TICKS + 1) * 2];
        int filled = 0;
        for (int tick = 0; tick <= PATH_TICKS; tick++) {
            if (tick % PATH_POINT_TICKS == 0) {
                path[filled++] = probe.x;
                path[filled++] = probe.z;
            }
            probe.step();
        }
        return path;
    }

    /** Stand-in aircraft for the path ahead that reads the real flight and changes nothing */
    private final class PathProbe {

        private final FlightInput in;
        private final double fit = turnFit();
        private final double groundShare = st.speed > 1.0
                ? FlightState.clamp(st.groundSpeed / st.speed, 0.3, 1.0) : 1.0;
        private ApMode mode = lastMode;
        private boolean steering = true;
        private double x = st.posX;
        private double z = st.posZ;
        private double track = st.track;
        private double roll = st.roll;
        private double rollRate = lastPDem;
        private double speed = Math.max(st.groundSpeed, 1.0);
        private double speedDemand = speedAsked(cruise);
        private double y = st.posY;
        private double altDemand = Double.NaN;
        // a climb is kept up with unless the bank has been cut for it for a second
        private final double climbAbility = bankCutTicks > 20 && !Double.isNaN(telHDem) && telHDem - st.posY > 12.0
                && st.climbRate < lastHdotDem - 1.0 ? Math.max(st.climbRate, 0.5) : gains.climbMax * 0.9;
        private final boolean bankLimiterOff = terminalPhase || strikeDive || bankLimitOff;
        private final double roomOpen = !airborne || terminalPhase || strikeDive ? BANK_OPEN : bankLimitOff ? lateralRoom() : bankRoom(BANK_OPEN);
        private double capNow = !airborne || terminalPhase || strikeDive || bankLimitOff ? BANK_OPEN : bankCap;
        private double room = Math.min(roomOpen, capNow);
        private double planNow = Double.isNaN(roomPlan) ? room : Math.min(room, roomPlan);
        private final double planTop = Double.isNaN(roomPlanOpen) ? BANK_OPEN : roomPlanOpen;
        private final double rollRateMost = Math.min(rollRateLimit,
                Double.isNaN(rollShownPerV) ? ROLL_RATE_MAX : Math.max(Math.toRadians(4.0), rollShownPerV * Math.max(st.speed, 4.0)));
        private double holdTrack = holdYaw;
        private final double turnRollRate = cornerRollRate();
        private final Approach coming = mode == ApMode.AUTO && hasPrevWp ? approach.copy() : new Approach();
        private boolean capturing = fbwbHdgCapture;
        private double stick = fbwaRollStick;
        private final double stickBank;
        private double climbLeft;
        private int index;
        private double legX = st.posX;
        private double legZ = st.posZ;
        private boolean orbiting;
        private double orbitX, orbitZ;
        private int orbitDir;
        private final double radius;
        private int landStage;
        private final double[][] corners = new double[3][2];
        private int cornerCount;
        private int corner;
        private double cornerRadius;

        PathProbe(FlightInput in) {
            this.in = in;
            radius = FlightState.clamp(in.loiterRadius(), 40.0, 1000.0);
            stickBank = fbwaBankLimit(in, st.speed);
            switch (mode) {
                case FBWA -> steering = !onGround();
                case FBWB -> altDemand = holdAlt;
                case LOITER -> beginOrbit(loiterCx, loiterCz, loiterAlt, loiterDir);
                case GUIDED -> {
                    FlightInput.Waypoint target = in.guidedTarget();
                    steering = target != null && !onGround();
                    if (target != null && target.equals(guidedLeg)) {
                        legX = prevWpX;
                        legZ = prevWpZ;
                    }
                }
                case AUTO -> {
                    var wps = in.waypoints();
                    steering = !onGround();
                    index = Math.min(wpIndex, Math.max(0, wps.size() - 1));
                    if (hasPrevWp) {
                        legX = prevWpX;
                        legZ = prevWpZ;
                    }
                    if (loiterActive && !wps.isEmpty()) {
                        FlightInput.Waypoint last = wps.get(wps.size() - 1);
                        beginOrbit(last.x(), last.z(), last.y(), loiterDir);
                    }
                }
                case TAKEOFF -> climbLeft = Double.isNaN(tkPlanAlt)
                        ? Math.max(8.0, in.takeoffClimb()) - (st.posY - tkStartAlt)
                        : Math.max(tkPlanAlt, tkStartAlt + 8.0) - st.posY;
                case LAND -> {
                    landStage = Math.min(landPhase, 2);
                    if (landPhase == 0 && landPlanned) {
                        cornerCount = landPtCount;
                        corner = landPtIndex;
                        cornerRadius = landRadius;
                        legX = landLegX;
                        legZ = landLegZ;
                        for (int i = 0; i < cornerCount; i++) {
                            corners[i][0] = landPts[i][0];
                            corners[i][1] = landPts[i][1];
                        }
                    } else if (landPhase == 0) {
                        planCorners();
                    }
                }
                case AUTOTUNE -> {
                    steering = tuneVerifyActive && verifyCount > 0 && verifyIndex < verifyCount;
                    index = verifyIndex;
                    legX = verifyPrevX;
                    legZ = verifyPrevZ;
                }
                default -> steering = false;
            }
        }

        private void beginOrbit(double centreX, double centreZ, double alt, int dir) {
            orbiting = true;
            orbitX = centreX;
            orbitZ = centreZ;
            altDemand = alt;
            orbitDir = dir;
        }

        // Flies the height a step and returns what the cascade leaves of the bank
        private double bankLimit() {
            if (Double.isNaN(altDemand)) {
                return BANK_MAX;
            }
            double wanted = FlightState.clamp((altDemand - y) / gains.tTime, -gains.sinkMax, gains.climbMax);
            double climb = Math.min(wanted, climbAbility);
            y += climb * DT;
            double deficit = altDemand - y;
            return !bankLimiterOff && deficit > 12.0 && climb < wanted - 1.0 ? bankAllowance(deficit) : BANK_MAX;
        }

        void step() {
            capNow = Math.min(BANK_OPEN, capNow + BANK_REOPEN * DT);
            room = Math.min(roomOpen, capNow);
            planNow = Math.min(Math.min(room, planTop), planNow + PLAN_RISE * DT);
            double commanded = command();
            // FBWA's own bank limit is in the command and may pass navigation's
            double limit = Math.min(mode == ApMode.FBWA ? stickBank : bankLimit(), room);
            double command = FlightState.clamp(commanded, -limit, limit);
            double demand = FlightState.clamp(FlightState.wrapAngle(command - roll) * gains.attPRoll,
                    -rollRateMost, rollRateMost);
            rollRate = slewTo(rollRate, demand, ROLL_ACC_MAX * DT);
            roll += rollRate * DT;
            track = FlightState.wrapAngle(track
                    + fit * G * Math.tan(FlightState.clamp(roll, -1.2, 1.2)) / Math.max(speed, 3.0) * DT);
            x += speed * Math.sin(track) * DT;
            z -= speed * Math.cos(track) * DT;
            if (mode != ApMode.FBWA) {             // FBWA holds no speed so it keeps the one it has
                speed += FlightState.clamp(bankedSpeed(speedDemand, Math.cos(roll)) * groundShare - speed,
                        -PATH_ACCEL * DT, PATH_ACCEL * DT);
            }
        }

        private double fbwaRoll() {
            stick = slewTo(stick, in.pilotTurn(), FBWA_STICK_RATE * DT);
            return stick * stickBank;
        }

        private double fbwbRoll() {
            if (capturing) {
                holdTrack = track;
                if (Math.abs(roll) >= FBWB_CAPTURE_BANK) {
                    return 0.0;
                }
                capturing = false;
            }
            return headingRoll(track, holdTrack);
        }

        private double command() {
            if (orbiting) {
                if (orbitDir == 0) {
                    orbitDir = loiterSide(x, z, track, orbitX, orbitZ);
                }
                return orbitRoll(x, z, track, speed, radius, orbitDir, orbitX, orbitZ);
            }
            return switch (mode) {
                case FBWA -> fbwaRoll();
                case FBWB -> in.pilotTurn() != 0 ? Math.signum(in.pilotTurn()) * PILOT_BANK : fbwbRoll();
                case GUIDED -> guided();
                case AUTO -> route();
                case TAKEOFF -> takeoff();
                case LAND -> landing();
                case AUTOTUNE -> verifyRoute();
                default -> 0.0;
            };
        }

        private double guided() {
            FlightInput.Waypoint target = in.guidedTarget();
            altDemand = target.y();
            double command = l1Roll(x, z, track, speed, legX, legZ, target.x(), target.z());
            double dx = target.x() - x;
            double dz = target.z() - z;
            boolean passed = (target.x() - legX) * dx + (target.z() - legZ) * dz < 0.0;
            if (Math.sqrt(dx * dx + dz * dz) < target.radius() || passed) {
                beginOrbit(target.x(), target.z(), target.y(), 0);
            }
            return command;
        }

        private double route() {
            var wps = in.waypoints();
            if (wps.isEmpty()) {
                return headingRoll(track, holdTrack);
            }
            FlightInput.Waypoint wp = wps.get(index);
            altDemand = wp.y();
            boolean lastWp = index == wps.size() - 1;
            if (in.oneWay() && lastWp) {
                return strikeReattack ? headingRoll(track, Math.atan2(x - wp.x(), -(z - wp.z())))
                        : l1Roll(x, z, track, speed, legX, legZ, wp.x(), wp.z());
            }
            boolean turning = coming.phase != 0;
            // a turn begun with the wings level has the room there is with them level
            double plan = Math.abs(roll) < Math.toRadians(8.0) && !Double.isNaN(roomLevel) ? Math.min(planNow, roomLevel) : planNow;
            double command = approachBank(coming, x, z, track, roll, speed, wp.x(), wp.z(), Math.min(plan, BANK_MAX), fit,
                    turnRollRate, speedDemand * groundShare);
            if (Double.isNaN(command)) {
                if (turning) {
                    legX = x;
                    legZ = z;
                }
                command = l1Roll(x, z, track, speed, legX, legZ, wp.x(), wp.z());
            }
            double dx = wp.x() - x;
            double dz = wp.z() - z;
            boolean reached = Math.sqrt(dx * dx + dz * dz) < wp.radius();
            if (!reached && coming.phase == 0 && (wp.x() - legX) * dx + (wp.z() - legZ) * dz < 0.0) {
                if (++coming.misses > POINT_TRIES) {
                    reached = true;
                } else {
                    coming.begin();
                }
            }
            if (reached) {
                legX = wp.x();
                legZ = wp.z();
                coming.next();
                if (in.oneWay()) {
                    index = Math.min(index + 1, wps.size() - 1);
                } else if (lastWp) {
                    routeDone(wp);
                } else {
                    index++;
                }
            }
            return command;
        }

        private void routeDone(FlightInput.Waypoint last) {
            switch (in.endAction()) {
                case FlightInput.END_LOITER -> beginOrbit(last.x(), last.z(), last.y(), 0);
                case FlightInput.END_RTL -> {
                    if (in.runway() != null && in.runway().valid()) {
                        mode = ApMode.LAND;
                        landStage = 0;
                        planCorners();
                    } else {
                        beginOrbit(last.x(), last.z(), last.y(), 0);
                    }
                }
                default -> index = 0;
            }
        }

        private double takeoff() {
            boolean rolling = tkPhase == 0 && speed < (gains.tunedSpeed ? vMinNow * 1.2 : 9.0);
            if (!rolling) {
                climbLeft -= Math.max(st.climbRate, 2.0) * DT;
            }
            if (climbLeft <= 0.0) {
                legX = x;
                legZ = z;
                y = st.posY + Math.max(0.0, climbLeft);
                var wps = in.waypoints();
                if (tkGuided) {
                    mode = ApMode.GUIDED;
                } else if (wps.isEmpty()) {
                    mode = ApMode.FBWB;
                    holdTrack = track;
                } else {
                    mode = ApMode.AUTO;
                    index = tkResumeWp >= 0 ? Math.min(tkResumeWp, wps.size() - 1) : 0;
                }
            }
            return headingRoll(track, tkYaw);
        }

        private void planCorners() {
            FlightInput.Runway rw = in.runway();
            if (rw == null || !rw.valid()) {
                return;
            }
            double dirX = rw.endX() - rw.startX();
            double dirZ = rw.endZ() - rw.startZ();
            double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
            dirX /= dirLen;
            dirZ /= dirLen;
            double approach = approachLength(in);
            cornerRadius = patternRadius();
            cornerCount = patternCorners(corners, x, z, cornerRadius, dirX, dirZ,
                    rw.startX() - dirX * approach, rw.startZ() - dirZ * approach);
            corner = 0;
            legX = x;
            legZ = z;
        }

        private double landing() {
            FlightInput.Runway rw = in.runway();
            if (rw == null || !rw.valid()) {
                return headingRoll(track, holdTrack);
            }
            double dirX = rw.endX() - rw.startX();
            double dirZ = rw.endZ() - rw.startZ();
            double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
            dirX /= dirLen;
            dirZ /= dirLen;
            double approach = approachLength(in);
            double entryX = rw.startX() - dirX * approach;
            double entryZ = rw.startZ() - dirZ * approach;
            if (landStage == 0) {
                altDemand = rw.alt() + 55.0;
                boolean patternLeg = corner < cornerCount;
                double tx = patternLeg ? corners[corner][0] : entryX;
                double tz = patternLeg ? corners[corner][1] : entryZ;
                double command = l1Roll(x, z, track, speed, legX, legZ, tx, tz);
                double ex = tx - x;
                double ez = tz - z;
                boolean passed = patternLeg && (tx - legX) * ex + (tz - legZ) * ez < 0.0;
                double capture = patternLeg ? Math.max(45.0, cornerRadius * 0.95) : 45.0;
                if (Math.sqrt(ex * ex + ez * ez) < capture || passed) {
                    if (patternLeg) {
                        legX = tx;
                        legZ = tz;
                        corner++;
                        landStage = corner >= cornerCount ? 1 : 0;
                    } else {
                        landStage = 1;
                    }
                }
                return command;
            }
            altDemand = Double.NaN;
            speedDemand = Math.max(vMinNow * st.law.speedForLoad(st.law.square() ? CRUISE_LIFT_ROOM_SQUARE : 1.3), 8.0);
            if (landStage == 1 && (rw.startX() - x) * dirX + (rw.startZ() - z) * dirZ > 0.0) {
                return l1Roll(x, z, track, speed, entryX, entryZ, rw.endX(), rw.endZ());
            }
            return headingRoll(track, Math.atan2(dirX, -dirZ));
        }

        private double verifyRoute() {
            if (index >= verifyCount) {
                return headingRoll(track, track);
            }
            double tx = verifyPts[index][0];
            double tz = verifyPts[index][1];
            altDemand = verifyPts[index][2];
            double command = l1Roll(x, z, track, speed, legX, legZ, tx, tz);
            double dx = tx - x;
            double dz = tz - z;
            boolean passed = (tx - legX) * dx + (tz - legZ) * dz < 0.0;
            double capture = Math.min(120.0, Math.max(35.0, (routeRadius > 5.0 ? routeRadius : 60.0) * 0.6));
            if (Math.sqrt(dx * dx + dz * dz) < capture || passed) {
                legX = tx;
                legZ = tz;
                index++;
            }
            return command;
        }
    }

    private Surfaces recover() {
        Surfaces out = new Surfaces();
        boolean slow = st.speed < vMinNow * 1.15;
        boolean diving = st.pitch < Math.toRadians(-20);
        out.throttle = Math.min(diving && !slow ? 0.15 : 1.0, speedCap());
        double pitchCmd = slow ? Math.toRadians(-4) : Math.toRadians(8);
        cascade(out, 0.0, pitchCmd, false);
        phase = Lang.tr("phase.recover");
        boolean stable = Math.abs(st.roll) < Math.toRadians(20)
                && st.pitch > Math.toRadians(-10) && st.pitch < Math.toRadians(25)
                && st.speed > vMinNow * 1.1
                && st.climbRate > -3.0;
        recoverStable = stable ? recoverStable + 1 : 0;
        if (recoverStable > 40) {
            out.newMode = recoverReturn;
        }
        // down and stopped is no upset to fly out of so the autopilot goes off
        recoverGround = onGround() ? recoverGround + 1 : 0;
        if (recoverGround > 60) {
            out.throttle = 0.0;
            out.newMode = ApMode.OFF;
        }
        return out;
    }

    public void writeTelemetry(com.createardunautics.autopilot.FlightTelemetry.Row row) {
        row.posX = st.posX;
        row.posY = st.posY;
        row.posZ = st.posZ;
        row.velX = st.velX;
        row.velY = st.velY;
        row.velZ = st.velZ;
        row.speed = st.speed;
        row.groundSpeed = st.groundSpeed;
        row.climbRate = st.climbRate;
        row.vdot = filteredVdot;

        row.rollDeg = Math.toDegrees(st.roll);
        row.pitchDeg = Math.toDegrees(st.pitch);
        row.yawDeg = Math.toDegrees(st.yaw);
        row.trackDeg = Math.toDegrees(st.track);
        row.pDegS = Math.toDegrees(st.p);
        row.qDegS = Math.toDegrees(st.q);
        row.rDegS = Math.toDegrees(st.r);
        row.sideslip = st.sideslip;

        row.rollCmdDeg = Math.toDegrees(telRollCmd);
        row.pitchCmdDeg = Math.toDegrees(telPitchCmd);
        row.pDemDegS = Math.toDegrees(lastPDem);
        row.qDemDegS = Math.toDegrees(lastQDem);
        row.rDemDegS = Math.toDegrees(lastRDem);

        row.hDem = telHDem;
        row.hdotDem = lastHdotDem;
        row.terrainFloor = curFloor;
        row.vDem = telVDem;
        row.vdotDem = telVdotDem;
        row.ebErr = telEbErr;
        row.throttleInt = throttleInt;
        row.pitchInt = pitchInt;

        row.wpIndex = wpIndex;

        row.vMin = gains.vMin;
        row.vMax = gains.vMax;
        row.cruise = cruise;
        row.climbMax = gains.climbMax;
        row.sinkMax = gains.sinkMax;
        row.trimThrottle = gains.trimThrottle;
        row.trimPitch = gains.trimPitch;
        row.attPRoll = gains.attPRoll;
        row.attPPitch = gains.attPPitch;

        row.rollFf = gains.rollFf;
        row.rollP = gains.rollP;
        row.rollI = gains.rollI;
        row.rollD = gains.rollD;
        row.rollSign = gains.rollSign;
        row.pitchFf = gains.pitchFf;
        row.pitchP = gains.pitchP;
        row.pitchI = gains.pitchI;
        row.pitchD = gains.pitchD;
        row.pitchSign = gains.pitchSign;
        row.yawFf = gains.yawFf;
        row.yawP = gains.yawP;
        row.yawI = gains.yawI;
        row.yawD = gains.yawD;
        row.yawSign = gains.yawSign;

        row.terminalPhase = terminalPhase ? 1.0 : 0.0;
        row.liftExcess = adaptor.liftExcess ? 1.0 : 0.0;
        row.needRetune = adaptor.needRetune ? 1.0 : 0.0;

        row.gyroRollSig = gyroRollSig;
        row.gyroPitchSig = gyroPitchSig;
        row.turnRadius = gains.turnRadius;
        row.bankSink = gains.bankSink;
        row.tPitchP = gains.tPitchP;
        row.tPitchFbR = gains.tPitchFbR;

        row.aoaDeg = Math.toDegrees(st.aoa);
        row.pressure = st.pressure;
        row.bankCapDeg = Math.toDegrees(airborne ? bankRoom() : BANK_OPEN);
        row.pitchCapUpDeg = Math.toDegrees(pitchCapUp);
        row.pitchCapDownDeg = Math.toDegrees(pitchCapDown);
        row.thrCap = thrCap;
        row.authBoost = authBoost;
        row.rollIdB = gains.rollIdB;
        row.rollIdA = gains.rollIdA;
        row.pitchIdB = gains.pitchIdB;
        row.pitchIdA = gains.pitchIdA;
        row.rollMod = rollPid.mod();
        row.pitchMod = pitchPid.mod();
        row.rollFfUsed = rollPid.ff;
        row.rollPUsed = rollPid.kp;
        row.pitchFfUsed = pitchPid.ff;
        row.pitchPUsed = pitchPid.kp;
        row.liftC0 = lift.known() ? lift.c0() : 0.0;
        row.liftC1 = lift.known() ? lift.c1() : 0.0;
        row.liftC2 = lift.known() ? lift.c2() : 0.0;
        row.trimA = trimId.known() ? trimId.a() : 0.0;
        row.trimB = trimId.known() ? trimId.b() : 0.0;
        row.lawKind = st.law.kind();
        row.tTime = lift.known() ? FlightState.clamp(3.0 * pathLag(), gains.tTime, 12.0) : gains.tTime;
    }
}
