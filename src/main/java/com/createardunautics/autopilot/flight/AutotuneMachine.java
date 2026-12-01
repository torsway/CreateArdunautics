package com.createardunautics.autopilot.flight;

import com.createardunautics.core.Lang;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

public final class AutotuneMachine {

    /** What the tuner wants this tick with NaN surfaces left to the cascade */
    public static final class TuneCmd {
        public double aileron = Double.NaN;
        public double elevator = Double.NaN;
        public double rudder = Double.NaN;
        public double throttle = Double.NaN;
        public double rollCmd = 0.0;          // roll attitude rad
        public double pitchCmd = Double.NaN;  // NaN leaves pitch to TECS
        public boolean done;
        public boolean gainsChanged;
        public Component label = Component.empty();
        public boolean verifying;
        public boolean expectSlow;
        // NaN for the working altitude
        public double altDem = Double.NaN;
        public boolean freeBank;
        // -1 leaves the level to the core
        public int gyroRoll = -1;
        public int gyroPitch = -1;
    }

    private static final int PH_POLARITY = 0, PH_ROLL_FF = 1, PH_ROLL_RELAY = 2, PH_PITCH_FF = 3,
            PH_PITCH_RELAY = 4, PH_YAW_FF = 5, PH_SPEED_MAX = 6, PH_SPEED_GLIDE = 7,
            PH_TURN = 8, PH_GYRO_ROLL = 9, PH_GYRO_PITCH = 10, PH_DONE = 11,
            PH_ALT_STEP = 12,
            PH_BANK_COMP = 13,
            PH_TRIM = 14,
            PH_PITCH_STEP = 15,
            PH_YAW_CHECK = 16;

    private static final double TURN_TEST_BANK_FULL = Math.toRadians(30);
    private double turnTestBank = TURN_TEST_BANK_FULL;

    // under the lift fix the turn test keeps energy loop power or it slows into the corner
    private boolean turnOnPower;

    public void setTurnOnPower(boolean on) {
        turnOnPower = on;
    }

    public void setTurnBank(double bank) {
        turnTestBank = FlightState.clamp(bank, Math.toRadians(10), TURN_TEST_BANK_FULL);
    }

    private double turnRoomSum;
    private int turnRoomCount;

    public void turnRoom(double room) {
        if (phase == PH_TURN && tick > 40) {
            turnRoomSum += room;
            turnRoomCount++;
        }
    }
    // strongest hold first so the sweep only loosens with 1 gripping hardest and 15 released
    private static final int[] GYRO_SWEEP_LEVELS = {1, 3, 5, 7, 9, 11, 13, 15};
    // ticks per level
    private static final int GYRO_SETTLE = 26, GYRO_HOLD = 40, GYRO_STEP = 40, GYRO_BACK = 40;
    // mild hold for an unresolved axis since a strong hold fights the elevator
    private static final int GYRO_PROVISIONAL = 11;
    // ties go to the stronger hold
    private static final double GYRO_MARGIN = 1.0;

    // scored route session
    /**
     * What the scored route flight observed
     */
    public static final class VerifyReport {
        public double latRms, vertRms, slipRms;
        public double turnRadius, turnSpeed, bankSink;
        public int turnSamples;
        public double climbAchieved, sinkAchieved;
        public boolean climbMeasured, sinkMeasured;
        public double cruiseAchieved, maxSpeed;
        public double ailSat, elevSat, rudSat;      // share of ticks with the surface pinned
        public boolean penalty;
        // closest approach to each route point m and the height error there
        public double[] pointMiss = new double[0];
        public double[] pointMissV = new double[0];
        public boolean unflyable;
        public Component unflyableWhy = Component.empty();
        public double legLen, turnRadiusPlanned;
    }

    private static final int STAGE_IDENTIFY = 0, STAGE_VERIFY = 1, STAGE_DECIDE = 2, STAGE_DONE = 3;
    // 0 so the route is flown once for the record and no search follows
    private static final int MAX_ITERATIONS = 0;
    private static final double IMPROVE_FACTOR = 0.98;
    private static final double TOL_LATERAL = 6.0;       // m RMS
    private static final double TOL_VERTICAL = 5.0;
    private static final double TOL_SLIP = 0.05;         // mean absolute sideslip fraction
    private static final double SLIP_WEIGHT = 40.0;      // sideslip to metres for one score
    private static final double NUDGE_STEP = 0.12;

    private static final int CAT_LAT = 0, CAT_VERT = 1, CAT_SLIP = 2;
    private static final int[] LADDER_LEN = {6, 9, 2};
    private static final int STEP_REWRITE_LAT = 4;
    private static final int STEP_REWRITE_VERT = 6;

    private int stage;
    private int iteration;
    private int noImprove;
    private final int[] noImproveCat = new int[3];
    private static final int NO_IMPROVE_CAT = 6;
    private double bestScore = Double.MAX_VALUE;
    private double bestLat, bestVert, bestSlip;
    private double bestAilSat, bestElevSat, bestRudSat;
    private final FlightGains bestGains = new FlightGains();
    private boolean haveBest;
    private int verifyEpoch;
    private boolean verifyPending;
    private double latRms, vertRms, slipRms;
    private VerifyReport report = new VerifyReport();
    private boolean lateralGood, verticalGood, slipGood;
    private final int[] ladder = new int[3];
    private final int[] ladderDir = {1, 1, 1};
    private final int[] knobFails = new int[3];
    private final boolean[] catExhausted = new boolean[3];
    private int lastCat = -1;
    private int lastStep = -1;
    private Component resultLabel = Lang.tr("tune.result.done");

    private boolean verifyOnly, verifyOnlyStart;
    private int voCount;
    private double voSumLat, voSumVert, voSumSlip, voSumScore, voSumScoreSq, voLastScore;
    private double voMissSum;
    private int voMissCount;

    public void beginVerifyOnly() {
        verifyOnly = true;
        verifyOnlyStart = true;
        baselineLeft = 0;
        resultLabel = Lang.tr("tune.result.verify_only");
    }

    public boolean isVerifyOnly() {
        return verifyOnly;
    }

    private static final double STEP_ROLL = 0.5, STEP_PITCH = 0.4, STEP_YAW = 0.5;
    private static final double RELAY_AMP = 0.35;
    private static final double RELAY_HYST = Math.toRadians(6.0);
    // least ticks of a twitch and of a settle
    private static final int TWITCH_TICKS = 20, SETTLE_TICKS = 26;
    private static final int FF_TWITCH_MAX = 60;
    private static final int RELAY_SWITCHES_SKIP = 2, RELAY_SWITCHES_NEED = 8;
    private static final int RELAY_TIMEOUT = 500;

    private int phase;
    private int sub;                 // step within the phase and 3 is always the guard's recovery
    private int tick;
    private int twitchNo;
    private double accum;
    private int accumCount;
    private final double[] responses = new double[4];

    private int relaySign = 1;
    private int switches;
    private int ticksSinceSwitch;
    private double halfPeriodSum;
    private int halfPeriodCount;
    private double ampPeak;
    private double ampSum;
    private int ampCount;
    private int relayTicks;

    private double turnRateSum;
    private double turnSinkSum;
    private double turnSpeedSum;
    private int turnSamples;
    private double filteredAccel;
    private double accelSeen;
    private double decelSeen;
    private double lastSpeedSample = Double.NaN;
    private int gyroLevelIdx;
    private int gyroBestLevel;
    private double gyroBestScore;
    private int gyroWorseRun;
    private int gyroSeg;                 // 0 settle 1 hold 2 step 3 release apart from sub
    private boolean gGuardHit;
    private double gyroPeakReached;
    private int gyroFlips;
    private double gyroLastRate;
    private double gyroPeakSinceCross;
    private double gHoldErrSum;
    private int gHoldCount;
    private int gRecoverTicks;
    private boolean gRecovered;
    private double gOvershoot;
    private double gHoldAlt;
    private int gyroTicksTotal;
    private int tunedGyroRoll = -1;
    private int tunedGyroPitch = -1;

    // the short pre-trim pass of level run and trim is -1 and the recorded pass 1
    private int speedPass;

    private static boolean gyroSweepNeeded(int gyroMode) {
        return gyroMode == 2 || pitchDynamicMode(gyroMode);
    }
    private int sweepIdx, sweepCount, climbRetries;
    private double ffPrevRate;
    private int ffSettled, ffTailIdx;
    private final double[] ffTail = new double[8];
    private double identSpeedSum;
    private int identSpeedCount;
    private double sweepBest, sweepBestPitch, sweepSum, sweepPitchSum;
    private double sweepAchMin, sweepAchMax;
    private int sweepAchCount;
    private double sinkBest, sinkBestPitch;
    private double vMaxAnySeen;
    private double vMaxClimbSeen;
    private double vMinSeen;
    private int glideRun, glideRetries;
    private double glideVMin1, glideSink1;
    private double accelSum, decelSum;
    private int accelCount, decelCount;
    private double turnRadius1 = Double.NaN, turnSpeed1, turnSink1;
    private int turnRetries;
    private int turnHold;
    private double turnRollSum;
    private int turnRollCount;
    private double turnRadiusOk = Double.NaN, turnSpeedOk, turnSinkOk;

    private double vMaxSeen;
    private double glidePitch;
    private double filteredHdot;
    private double sinkSum;
    private int sinkCount;
    private double holdAltRef = Double.NaN;
    private double floorRef = Double.NEGATIVE_INFINITY;
    private boolean restartPending;
    private int restarts;
    private int protHits;
    private int protGrace;
    private int phaseRestarts;
    private static final int MAX_PHASE_RESTARTS = 6;
    private boolean restartsExhausted;
    private boolean protExempt;
    private int staticRoll = 15, staticPitch = 15;
    private double lastThrottle;
    private int lastGyroPitch = -1;

    public void setFloor(double y) {
        floorRef = y;
    }

    void setCascadeSurfaces(double ail, double elev, double rud) {
        cascadeSurf[0] = ail;
        cascadeSurf[1] = elev;
        cascadeSurf[2] = rud;
    }

    void setAppliedSurfaces(double ail, double elev, double rud) {
        appliedSurf[0] = ail;
        appliedSurf[1] = elev;
        appliedSurf[2] = rud;
    }

    void setRateDemands(double p, double q, double r) {
        rateDem[0] = p;
        rateDem[1] = q;
        rateDem[2] = r;
    }

    void setPitchCommand(double pitch) {
        lastPitchCmd = pitch;
    }

    private double lastPitchCmd = Double.NaN;

    /**
     * Spread of a signal about its own straight-line trend
     */
    private static final class Spread {
        private double n, st, stt, sx, stx, sxx;

        void reset() {
            n = 0.0;
            st = 0.0;
            stt = 0.0;
            sx = 0.0;
            stx = 0.0;
            sxx = 0.0;
        }

        void add(double t, double x) {
            if (!Double.isFinite(x)) {
                return;
            }
            n++;
            st += t;
            stt += t * t;
            sx += x;
            stx += t * x;
            sxx += x * x;
        }

        double sd() {
            if (n < 20) {
                return 0.0;
            }
            double vt = stt - st * st / n;
            double cov = stx - st * sx / n;
            double vx = sxx - sx * sx / n;
            return Math.sqrt(Math.max(0.0, (vt > 1.0E-9 ? vx - cov * cov / vt : vx) / n));
        }
    }

    /**
     * The pitch loop in a hold for the energy loop's swing test
     */
    private final class SwingMeter {
        private final Spread cmd = new Spread();
        private final Spread pitch = new Spread();
        private final Spread q = new Spread();
        private final Spread qDem = new Spread();
        private final double[] trace = new double[480];
        private int traced;

        void reset() {
            cmd.reset();
            pitch.reset();
            q.reset();
            qDem.reset();
            traced = 0;
        }

        void add(double t, FlightState st) {
            cmd.add(t, lastPitchCmd);
            pitch.add(t, st.pitch);
            q.add(t, st.q);
            qDem.add(t, rateDem[1]);
            if (traced < trace.length && Double.isFinite(lastPitchCmd)) {
                trace[traced++] = lastPitchCmd;
            }
        }

        // rad and 0 when the command does not repeat
        double swing() {
            return periodic() ? cmd.sd() : 0.0;
        }

        private boolean periodic() {
            int n = traced;
            if (n < 140) {
                return false;
            }
            double st = 0.0, stt = 0.0, sx = 0.0, stx = 0.0;
            for (int i = 0; i < n; i++) {
                st += i;
                stt += (double) i * i;
                sx += trace[i];
                stx += i * trace[i];
            }
            double vt = stt - st * st / n;
            double slope = vt > 1.0E-9 ? (stx - st * sx / n) / vt : 0.0;
            double mean = sx / n;
            double tMean = st / n;
            double[] r = new double[n];
            double ac0 = 0.0;
            for (int i = 0; i < n; i++) {
                r[i] = trace[i] - mean - slope * (i - tMean);
                ac0 += r[i] * r[i];
            }
            ac0 /= n;
            return repeats(r, ac0);
        }

        boolean follows() {
            return q.sd() <= 1.5 * Math.max(qDem.sd(), Math.toRadians(0.5));
        }

        double pitchSwing() {
            return pitch.sd();
        }
    }

    static boolean repeats(double[] r, double ac0) {
        int n = r.length;
        if (ac0 < 1.0E-12) {
            return false;
        }
        boolean dipped = false;
        for (int lag = 4; lag <= Math.min(120, n - 60); lag += 2) {
            double s = 0.0;
            for (int i = 0; i + lag < n; i++) {
                s += r[i] * r[i + lag];
            }
            double c = s / (n - lag) / ac0;
            if (!dipped) {
                dipped = c < 0.0;
            } else if (c >= 0.4) {
                return true;
            }
        }
        return false;
    }

    private static final double SWING_LIMIT = Math.toRadians(1.2);
    private static final double FB_CUT = 0.6;

    private final double[] cascadeSurf = new double[3];
    private final double[] appliedSurf = new double[3];
    private final double[] rateDem = new double[3];
    private final double[] levelTrim = new double[3];
    private final int[] levelTrimCount = new int[3];
    private final double[] phaseEntryTrim = new double[3];
    private final int[] phaseEntryCount = new int[3];
    private double sessionTrim0 = Double.NaN;
    private double ffTrim;
    private double ffStep;
    private final double[] ffApplied = new double[4];
    private final double[] ffBaseline = new double[4];
    private double ffSettleSurf, ffSettleRate, ffBaseSum;
    private int ffQuiet, ffBaseCount;
    private final double[] ffTailV = new double[8];
    private final double[] ffSpeed = new double[4];
    private double relayTrim, relayAmp = RELAY_AMP;
    private final double[] ffRate = new double[3];

    public void setLastThrottle(double value) {
        lastThrottle = Double.isFinite(value) ? value : 0.0;
    }

    public void setEmittedGyroPitch(int level) {
        lastGyroPitch = level;
    }

    public void setStaticGyro(int roll, int pitch) {
        staticRoll = roll;
        staticPitch = pitch;
    }

    // 15 is the block's default and means not configured
    private int provisional(boolean pitchAxis) {
        int stat = pitchAxis ? staticPitch : staticRoll;
        return stat >= 1 && stat < 15 ? stat : GYRO_PROVISIONAL;
    }

    public void setHoldAlt(double y) {
        if (!Double.isNaN(y)) {
            holdAltRef = y;
        }
    }

    public void reset() {
        phase = PH_POLARITY;
        sub = 0;
        tick = 0;
        asShareReset = false;
        asSwingBeforeCut = Double.NaN;
        asCutUseless = false;
        bcSwingBeforeCut = Double.NaN;
        bcCutUseless = false;
        lastPitchCmd = Double.NaN;
        twitchNo = 0;
        switches = 0;
        relayTicks = 0;
        psTry = 0;
        psBestScore = Double.MAX_VALUE;
        psHotFf = 0;
        psBestReached = false;
        psThenRelay = false;
        psSettleFailed = false;
        psRelayUndo = false;
        ycTry = 0;
        vMaxSeen = 0;
        holdAltRef = Double.NaN;
        cruiseMeasured = false;
        levelPitch = 0;
        levelPitchCount = 0;
        provisionalTrimNoted = false;
        resetPolarity();
        prevPhase = -1;
        needStabilize = false;
        stableTicks = 0;
        stabilizeTotal = 0;
        turnRateSum = 0;
        turnSinkSum = 0;
        turnSpeedSum = 0;
        turnSamples = 0;
        filteredAccel = 0;
        accelSeen = 0;
        decelSeen = 0;
        lastSpeedSample = Double.NaN;
        gyroLevelIdx = 0;
        gyroBestLevel = GYRO_PROVISIONAL;
        gyroBestScore = Double.MAX_VALUE;
        gyroTicksTotal = 0;
        tunedGyroRoll = -1;
        tunedGyroPitch = -1;
        speedPass = -1;
        restartPending = false;
        turnRadius1 = Double.NaN;
        turnRetries = 0;
        turnHold = 0;
        identSpeedSum = 0;
        identSpeedCount = 0;
        identRefSpeed = 0;
        climbRetries = 0;
        asTry = 0;
        asBestScore = Double.MAX_VALUE;
        bcTry = 0;
        bcBestScore = Double.MAX_VALUE;
        lastChange = null;
        notes.clear();
        awaitingConfirm = false;
        noiseEst = 1.5;
        restarts = 0;
        protHits = 0;
        protExempt = false;
        stage = STAGE_IDENTIFY;
        iteration = 0;
        noImprove = 0;
        bestScore = Double.MAX_VALUE;
        bestLat = 0;
        bestVert = 0;
        bestSlip = 0;
        bestAilSat = 0;
        bestElevSat = 0;
        bestRudSat = 0;
        haveBest = false;
        verifyEpoch = 0;
        verifyPending = false;
        latRms = 0;
        vertRms = 0;
        slipRms = 0;
        report = new VerifyReport();
        lateralGood = false;
        verticalGood = false;
        slipGood = false;
        for (int i = 0; i < 3; i++) {
            ladder[i] = 0;
            ladderDir[i] = 1;
            knobFails[i] = 0;
            noImproveCat[i] = 0;
            catExhausted[i] = false;
        }
        lastCat = -1;
        lastStep = -1;
        resultLabel = Lang.tr("tune.result.done");
        noiseLat = 4.0;
        noiseVert = 2.5;
        baselineLeft = 1;
        baselineRetries = 0;
        java.util.Arrays.fill(baseLat, 0.0);
        java.util.Arrays.fill(baseVert, 0.0);
        java.util.Arrays.fill(baseSlip, 0.0);
        pitchWeak = false;
        airframeFault = null;
        airframeFaultAxis = -1;
        sessionTrim0 = Double.NaN;
        clearFfSeries();
        ffSettled = 0;
        ffTailIdx = 0;
        java.util.Arrays.fill(halfBySign, 0.0);
        java.util.Arrays.fill(ampBySign, 0.0);
        java.util.Arrays.fill(countBySign, 0);
        for (int i = 0; i < 3; i++) {
            levelTrim[i] = 0;
            levelTrimCount[i] = 0;
            phaseEntryTrim[i] = 0;
            phaseEntryCount[i] = 0;
            appliedSurf[i] = 0;
            cascadeSurf[i] = 0;
        }
        for (int i = 0; i < 3; i++) {
            weakAxis[i] = false;
            asymmetry[i] = 1.0;
        }
        turnRollSum = 0;
        turnRollCount = 0;
        turnRadiusOk = Double.NaN;
        turnDirOk = 0;
        verifyOnly = false;
        verifyOnlyStart = false;
        voCount = 0;
        voSumLat = 0;
        voSumVert = 0;
        voSumSlip = 0;
        voSumScore = 0;
        voSumScoreSq = 0;
        voLastScore = 0;
        voMissSum = 0;
        voMissCount = 0;
    }

    private void observeLevelTrim(FlightState st) {
        // level attitude needs only steady height while the cascade flies the elevator
        if (Math.abs(st.roll) < Math.toRadians(5) && Math.abs(st.climbRate) < 1.0
                && Math.abs(appliedSurf[1] - cascadeSurf[1]) < 1.0E-6) {
            levelPitch += (st.pitch - levelPitch) * (levelPitchCount < 20 ? 0.2 : 0.02);
            levelPitchCount++;
        }
        // trim also needs still rates and steady height since a still nose in the glide is no trim
        boolean level = Math.abs(st.roll) < Math.toRadians(3)
                && Math.abs(st.p) < Math.toRadians(1.5)
                && Math.abs(st.q) < Math.toRadians(2.0)
                && Math.abs(st.r) < Math.toRadians(2.0)
                && Math.abs(st.climbRate) < 1.0;
        if (!level) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            // the cascade's own output is the trim only when the cascade is the one flying
            if (Math.abs(appliedSurf[i] - cascadeSurf[i]) > 1.0E-6) {
                continue;
            }
            levelTrim[i] += (cascadeSurf[i] - levelTrim[i]) * (levelTrimCount[i] < 20 ? 0.2 : 0.02);
            levelTrimCount[i]++;
        }
    }

    private double levelPitch;
    private int levelPitchCount;

    private void provisionalTrimPitch(TuneCmd cmd, FlightGains gains) {
        if (gains.tunedSpeed || cruiseMeasured || levelPitchCount < 40) {
            return;
        }
        double seen = FlightState.clamp(levelPitch, -0.30, 0.30);
        // only a plainly wrong default is replaced since the trim phase measures cruise at it
        double bar = Math.toRadians(provisionalTrimNoted ? 0.5 : 3.0);
        if (Math.abs(seen - gains.trimPitch) > bar) {
            if (!provisionalTrimNoted) {
                provisionalTrimNoted = true;
                note(Lang.tr("tune.level_pitch", Lang.num("%+.1f", Math.toDegrees(seen)),
                        Lang.num("%+.1f", Math.toDegrees(gains.trimPitch))));
            }
            gains.trimPitch = seen;
            cmd.gainsChanged = true;
        }
    }

    private boolean provisionalTrimNoted;

    public double levelTrim(int axis) {
        return axis >= 0 && axis < 3 && levelTrimCount[axis] >= 20 ? levelTrim[axis] : 0.0;
    }

    private void checkAirframeDrift() {
        // roll only since the elevator trim moves with throttle speed and gyro hold
        if (phaseEntryCount[0] < 20 || levelTrimCount[0] < 20) {
            return;
        }
        double moved = levelTrim[0] - phaseEntryTrim[0];
        double total = Double.isNaN(sessionTrim0) ? 0.0 : levelTrim[0] - sessionTrim0;
        if (Math.abs(moved) > 0.15) {
            note(Lang.tr("tune.trim_shift", Lang.num("%+.2f", moved), Lang.num("%+.2f", phaseEntryTrim[0]),
                    Lang.num("%+.2f", levelTrim[0]), Lang.num("%+.2f", total)));
            if (airframeFault == null) {
                airframeFault = Lang.tr("tune.fault.trim", Lang.num("%+.2f", total));
                airframeFaultAxis = -1;
            }
        }
    }

    public int verifyEpoch() {
        return verifyEpoch;
    }

    public int iteration() {
        return iteration;
    }

    public void verifyComplete(VerifyReport result) {
        this.report = result;
        this.latRms = result.latRms;
        this.vertRms = result.vertRms;
        this.slipRms = result.slipRms;
        this.verifyPending = true;
    }

    public boolean inRatePhases() {
        return stage == STAGE_IDENTIFY && (phase == PH_ROLL_FF || phase == PH_ROLL_RELAY
                || phase == PH_PITCH_FF || phase == PH_PITCH_RELAY || phase == PH_PITCH_STEP);
    }

    public boolean inYawSpeedPhases() {
        return stage == STAGE_IDENTIFY && (phase == PH_YAW_FF || phase == PH_YAW_CHECK || phase == PH_SPEED_MAX
                || phase == PH_SPEED_GLIDE || phase == PH_TRIM);
    }

    public void envelopeFromCore(int gyroMode) {
        coreRates = true;
        cruiseMeasured = true;
        speedPass = 1;
        leaveAltStep(null, null, gyroMode);
    }

    private boolean coreRates;

    public boolean levelTrimKnown(int axis) {
        return axis >= 0 && axis < 3 && levelTrimCount[axis] >= 20;
    }

    public void observeFlight(FlightState st) {
        observeLevelTrim(st);
    }

    public void ratesFromIdentification() {
        coreRates = true;
        sub = 0;
        tick = 0;
        twitchNo = 0;
        phase = PH_YAW_FF;
    }

    public int phaseIndex() {
        return phase;
    }

    // running commentary
    private final java.util.ArrayDeque<Component> notes = new java.util.ArrayDeque<>();
    private Component lastChange;
    private boolean awaitingConfirm;
    private double pendingScore, pendingLat, pendingVert, pendingSlip;
    private double noiseEst = 1.5;
    private double noiseLat = 4.0, noiseVert = 2.5;
    private int baselineLeft = 1;
    private int baselineRetries;
    private final double[] baseLat = new double[3];
    private final double[] baseVert = new double[3];
    private final double[] baseSlip = new double[3];

    void note(Component line) {
        if (notes.size() >= 64) {                 // bounded while nothing drains it
            notes.pollFirst();
        }
        notes.addLast(line);
    }

    public Component pollNote() {
        return notes.pollFirst();
    }

    private static Component indent(Component line) {
        return Component.literal("    ").append(line);
    }

    private Component defect() {
        return airframeFault == null ? Component.empty() : Lang.tr("tune.defect", airframeFault);
    }

    private static Component axisName(int axis) {
        return Lang.tr(axis == 0 ? "tune.axis.roll" : axis == 1 ? "tune.axis.pitch" : "tune.axis.yaw");
    }

    private int polAxis;
    private int polTick;
    private int polStage;
    private static final int POL_RELEVEL = 0, POL_BASE1 = 1, POL_PLUS = 2, POL_BASE2 = 3, POL_MINUS = 4,
            POL_BASE3 = 5;
    // shares of travel grown only while nothing is seen
    private static final double[] POL_AMPS = {0.06, 0.15, 0.4, 1.0};
    private int polLevel;
    private double polBase, polPlus, polMinus, polBase2, polBase3, polBaseSq;
    private int polBaseCount, polPlusCount, polMinusCount, polBase2Count, polBase3Count;
    private double polAtt0, polPitch0, polRoll0;
    private double polPrevRate;
    private int polStrongTicks, polSettled, polCalm, polAborts;
    private boolean polWasGuarded;
    private final boolean[] polKnown = new boolean[3];
    // rad/s per unit of travel
    private final double[] polGain = new double[3];
    private final boolean[] polGainLow = new boolean[3];
    private final boolean[] polGainSure = new boolean[3];
    private final double[] polSpeed = new double[3];
    private double polLastSpeed;
    private int polVerifyAxis = -1;
    private double polVerifyDev, polVerifyPrevSign;
    private double polVerifyPitch;
    private double polVerifyLastRate;
    private int polVerifyTicks;
    // ticks
    private static final int POL_BASE = 14, POL_PROBE = 22, POL_SAMPLE = 11;
    // rad/s over the hands-off drift
    private static final double POL_STRONG = Math.toRadians(4.0);
    // rad of roll pitch and heading a strong probe may spend
    private static final double[] POL_BUDGET = {Math.toRadians(6), Math.toRadians(4), Math.toRadians(6)};
    // rad/s per full travel above which an axis is only noted as very strong
    private static final double AUTHORITY_MAX = Math.toRadians(480);
    private static final double POL_SOFT_ROLL = Math.toRadians(25), POL_SOFT_PITCH = Math.toRadians(18);
    private static final int POL_RELEVEL_MAX = 120, POL_ABORTS_MAX = 4;
    private static final double POL_CALM_RATE = Math.toRadians(3.0);
    // level surface the probe steps around rather than neutral
    private final double[] polTrim = new double[3];
    private final double[] polTrimSum = new double[3];
    private final double[] polTrimEma = new double[3];
    private double polThrSum;
    private int polTrimCount;
    private double polThrottle = Double.NaN;
    private double polStepPlus, polStepMinus;
    private boolean polCascadeOk;
    private double polPitchRef = Double.NaN;
    // rad/s per m/s
    private static final double POL_VS_GAIN = Math.toRadians(0.5);
    private final boolean[] polFlipped = new boolean[3];
    private final int[] polRunaway = new int[3];
    private final double[] polRunPrev = new double[3];
    private final boolean[] polUnsettled = new boolean[3];
    // rad/s for roll pitch and yaw
    private static final double[] FF_TWITCH_RATE = {Math.toRadians(15), Math.toRadians(8), Math.toRadians(10)};
    private static final double RELAY_RATE = Math.toRadians(20);
    // twitchGain() reads 0.02 or less as no move
    private static final double FF_STEP_MIN = 0.025, RELAY_AMP_MIN = 0.025;
    private final boolean[] weakAxis = new boolean[3];
    private final double[] asymmetry = new double[3];
    private Component airframeFault;
    private int airframeFaultAxis = -1;
    // 0 both ways 1 right only and -1 left only
    private int turnDirOk;

    public int turnDirection() {
        return turnDirOk;
    }
    private boolean pitchWeak;

    private int prevPhase = -1;
    private boolean needStabilize;
    private int stableTicks;
    private int stabilizeTotal;

    public boolean isDone() {
        return stage == STAGE_DONE;
    }

    public TuneCmd step(FlightState st, FlightGains gains, double dt, int gyroMode) {
        TuneCmd cmd = new TuneCmd();
        if (protGrace > 0) {
            protGrace--;
        }
        if (Double.isNaN(holdAltRef)) {
            holdAltRef = st.posY;
        }
        observeLevelTrim(st);
        if (verifyOnlyStart) {
            verifyOnlyStart = false;
            beginVerify(cmd);
            return cmd;
        }
        switch (stage) {
            case STAGE_VERIFY -> {
                if (verifyPending) {
                    verifyPending = false;
                    stage = STAGE_DECIDE;
                    decideStage(cmd, gains);
                } else {
                    cmd.verifying = true;
                    cmd.gyroRoll = -1;               // the route flies the tuned gyro levels
                    cmd.gyroPitch = -1;
                    cmd.label = Lang.tr("tune.label.verify");
                }
            }
            case STAGE_DECIDE -> decideStage(cmd, gains);
            case STAGE_DONE -> {
                cmd.done = true;
                cmd.label = resultLabel;
            }
            default -> identifyStep(cmd, st, gains, dt, gyroMode);
        }
        return cmd;
    }

    private void verifyOnlyDecide(TuneCmd cmd) {
        double score = latRms + vertRms;
        voCount++;
        voSumLat += latRms;
        voSumVert += vertRms;
        voSumSlip += slipRms;
        voSumScore += score;
        voSumScoreSq += score * score;
        note(Lang.tr("tune.verify_only.flight", voCount,
                report != null && report.penalty ? Lang.tr("tune.flag.aborted")
                        : report != null && report.unflyable ? Lang.tr("tune.flag.unflyable") : Component.empty(),
                Lang.num("%.2f", score), Lang.num("%.2f", latRms), Lang.num("%.2f", vertRms),
                Lang.num("%.3f", slipRms)));
        if (report != null && report.unflyable) {
            note(indent(report.unflyableWhy));
            if (airframeFault == null) {
                airframeFault = report.unflyableWhy;
                airframeFaultAxis = -1;
            }
        }
        note(indent(describeObserved()));
        note(indent(describeMisses()));
        for (int i = 1; i < report.pointMiss.length; i++) {
            if (Double.isFinite(report.pointMiss[i])) {
                voMissSum += report.pointMiss[i];
                voMissCount++;
            }
        }
        boolean agree = voCount >= 2
                && Math.abs(score - voLastScore) < Math.max(3.0, 0.2 * Math.max(score, voLastScore));
        voLastScore = score;
        if ((voCount >= 2 && agree) || voCount >= 4) {
            double mean = voSumScore / voCount;
            double sd = Math.sqrt(Math.max(0.0, voSumScoreSq / voCount - mean * mean));
            resultLabel = Lang.tr("tune.result.verify_summary", Lang.num("%.1f", mean), Lang.num("%.1f", sd),
                    Lang.num("%.1f", voSumLat / voCount), Lang.num("%.1f", voSumVert / voCount), voCount);
            note(Lang.tr("tune.final", resultLabel)
                    .append(Lang.tr("tune.final.avg_miss",
                            Lang.num("%.0f", voMissCount > 0 ? voMissSum / voMissCount : 0.0)))
                    .append(defect()));
            stage = STAGE_DONE;
            return;
        }
        iteration++;
        beginVerify(cmd);
    }

    private Component describeMisses() {
        if (report == null || report.pointMiss.length == 0) {
            return Lang.tr("tune.misses.none");
        }
        MutableComponent line = Lang.tr("tune.misses.head");
        for (int i = 1; i < report.pointMiss.length; i++) {         // point 0 is the settle leg
            if (i > 1) {
                line.append(Lang.tr("tune.misses.sep"));
            }
            line.append(Double.isFinite(report.pointMiss[i]) ? Lang.num("%.0f", report.pointMiss[i]) : "-");
            if (Double.isFinite(report.pointMissV[i])) {
                line.append(Lang.tr("tune.misses.vertical", Lang.num("%.0f", report.pointMissV[i])));
            }
        }
        int last = report.pointMiss.length - 1;
        if (Double.isFinite(report.pointMiss[last])) {
            line.append(Lang.tr("tune.misses.last", Lang.num("%.0f", report.pointMiss[last]),
                    Lang.num("%.0f", report.pointMissV[last])));
        }
        return line;
    }

    private double catScore(int cat) {
        return cat == CAT_LAT ? latRms : cat == CAT_VERT ? vertRms : SLIP_WEIGHT * slipRms;
    }

    private double catBest(int cat) {
        return cat == CAT_LAT ? bestLat : cat == CAT_VERT ? bestVert : SLIP_WEIGHT * bestSlip;
    }

    private double tolLateral() {
        double r = report != null && report.turnRadiusPlanned > 5.0 ? report.turnRadiusPlanned : 0.0;
        return Math.max(TOL_LATERAL, r * 0.05);
    }

    private double catMargin(int cat) {
        double noise = cat == CAT_LAT ? noiseLat : cat == CAT_VERT ? noiseVert : SLIP_WEIGHT * 0.01;
        return Math.max(noise * 2.0, catBest(cat) * (1.0 - IMPROVE_FACTOR));
    }

    private boolean spoiledAnother(int worked) {
        for (int c = 0; c < 3; c++) {
            if (c != worked && catScore(c) > catBest(c) + catMargin(c)) {
                return true;
            }
        }
        return false;
    }

    private void decideStage(TuneCmd cmd, FlightGains gains) {
        if (verifyOnly) {
            verifyOnlyDecide(cmd);
            return;
        }
        if (report != null && report.unflyable && haveBest) {
            note(Lang.tr("tune.candidate_unflyable", iteration, report.unflyableWhy));
            note(indent(describeMisses()));
            awaitingConfirm = false;
            rejectCandidate(gains, cmd);
            if (iteration >= MAX_ITERATIONS
                    || (catExhausted[CAT_LAT] && catExhausted[CAT_VERT] && catExhausted[CAT_SLIP])) {
                finishSession(cmd, gains);
                return;
            }
            nextCandidate(cmd, gains);
            return;
        }
        if (baselineLeft > 0) {
            // an aborted or unflyable baseline is no measurement so it is flown again
            if (report != null && (report.penalty || report.unflyable)) {
                if (++baselineRetries <= 3) {
                    note(Lang.tr("tune.baseline.retry"));
                    beginVerify(cmd);
                    return;
                }
                note(Lang.tr("tune.baseline.give_up"));
                if (airframeFault == null) {
                    airframeFault = report.unflyable ? report.unflyableWhy : Lang.tr("tune.fault.route_failed");
                    airframeFaultAxis = -1;
                }
                finishSession(cmd, gains);
                return;
            }
            int slot = 0;
            baselineLeft = 0;
            java.util.Arrays.fill(baseLat, latRms);
            java.util.Arrays.fill(baseVert, vertRms);
            java.util.Arrays.fill(baseSlip, slipRms);
            note(Lang.tr("tune.baseline.sample", slot + 1, Lang.num("%.2f", latRms), Lang.num("%.2f", vertRms)));
            note(indent(describeMisses()));
            if (baselineLeft > 0) {
                beginVerify(cmd);
                return;
            }
            noiseLat = Math.max(0.5, spread(baseLat));
            noiseVert = Math.max(0.3, spread(baseVert));
            noiseEst = noiseLat + noiseVert;
            latRms = (baseLat[0] + baseLat[1] + baseLat[2]) / 3.0;
            vertRms = (baseVert[0] + baseVert[1] + baseVert[2]) / 3.0;
            slipRms = (baseSlip[0] + baseSlip[1] + baseSlip[2]) / 3.0;
            snapshotBest(gains, latRms + vertRms + SLIP_WEIGHT * slipRms);
            haveBest = true;
            note(Lang.tr("tune.baseline.result", Lang.num("%.2f", noiseLat), Lang.num("%.2f", noiseVert),
                    Lang.num("%.2f", latRms), Lang.num("%.2f", vertRms)));
            lateralGood = bestLat < tolLateral();
            verticalGood = bestVert < TOL_VERTICAL;
            slipGood = bestSlip < TOL_SLIP;
            if (lateralGood && verticalGood && slipGood) {
                note(Lang.tr("tune.baseline.already_good"));
            }
            finishSession(cmd, gains);
            return;
        }
        double score = latRms + vertRms + SLIP_WEIGHT * slipRms;
        Component verdict;
        if (awaitingConfirm) {
            awaitingConfirm = false;
            if (report != null && report.penalty) {
                note(Lang.tr("tune.confirm.aborted"));
                latRms = pendingLat;
                vertRms = pendingVert;
                slipRms = pendingSlip;
                rejectCandidate(gains, cmd);
                verdict = Lang.tr("tune.verdict.repeat_failed");
            } else {
                noiseEst = noiseEst * 0.7 + Math.abs(score - pendingScore) * 0.3;
                if (lastCat == CAT_LAT) {
                    noiseLat = Math.max(0.5, noiseLat * 0.7 + Math.abs(latRms - pendingLat) * 0.3);
                } else if (lastCat == CAT_VERT) {
                    noiseVert = Math.max(0.3, noiseVert * 0.7 + Math.abs(vertRms - pendingVert) * 0.3);
                }
                double mean = (score + pendingScore) * 0.5;
                latRms = (latRms + pendingLat) * 0.5;
                vertRms = (vertRms + pendingVert) * 0.5;
                slipRms = (slipRms + pendingSlip) * 0.5;
                int worked = Math.max(lastCat, 0);
                note(Lang.tr("tune.confirm.result", Lang.num("%.2f", score), Lang.num("%.2f", pendingScore),
                        Lang.num("%.2f", worked == CAT_LAT ? noiseLat : noiseVert), Lang.num("%.2f", mean),
                        catName(worked), Lang.num("%.2f", catBest(worked)), Lang.num("%.2f", catScore(worked))));
                if (catScore(worked) < catBest(worked) - catMargin(worked) && !spoiledAnother(worked)) {
                    snapshotBest(gains, mean);
                    noImprove = 0;
                    noImproveCat[Math.max(lastCat, 0)] = 0;
                    knobFails[Math.max(lastCat, 0)] = 0;
                    verdict = Lang.tr("tune.verdict.accepted");
                    retireRewriteRung();
                } else {
                    rejectCandidate(gains, cmd);
                    verdict = Lang.tr("tune.verdict.rejected_repeat");
                }
            }
        } else if (!haveBest) {
            if (report != null && report.penalty) {
                note(Lang.tr("tune.first_aborted"));
                beginVerify(cmd);
                return;
            }
            snapshotBest(gains, score);
            haveBest = true;
            verdict = Lang.tr("tune.verdict.first");
        } else if (lastCat >= 0 && catScore(lastCat) < catBest(lastCat) - catMargin(lastCat)
                && !spoiledAnother(lastCat)) {
            pendingScore = score;
            pendingLat = latRms;
            pendingVert = vertRms;
            pendingSlip = slipRms;
            awaitingConfirm = true;
            note(Lang.tr("tune.promising", iteration, Lang.num("%.2f", latRms + vertRms)));
            beginVerify(cmd);
            return;
        } else {
            rejectCandidate(gains, cmd);
            verdict = Lang.tr("tune.verdict.rejected_revert");
        }
        note(Lang.tr("tune.check_result", iteration,
                report != null && report.penalty ? Lang.tr("tune.flag.aborted") : Component.empty(),
                Lang.num("%.2f", latRms + vertRms), Lang.num("%.2f", latRms), Lang.num("%.2f", vertRms),
                Lang.num("%.3f", slipRms), verdict, Lang.num("%.2f", bestLat + bestVert)));
        if (lastChange != null) {
            note(indent(Lang.tr("tune.changed", lastChange)));
        }
        note(indent(describeObserved()));
        note(indent(describeMisses()));

        lateralGood = bestLat < tolLateral();
        verticalGood = bestVert < TOL_VERTICAL;
        slipGood = bestSlip < TOL_SLIP;

        boolean work = (!lateralGood && !catExhausted[CAT_LAT])
                || (!verticalGood && !catExhausted[CAT_VERT])
                || (!slipGood && !catExhausted[CAT_SLIP]);
        if (!work || iteration >= MAX_ITERATIONS) {
            finishSession(cmd, gains);
            return;
        }
        nextCandidate(cmd, gains);
    }

    private void finishSession(TuneCmd cmd, FlightGains gains) {
        stage = STAGE_DONE;
        boolean ok = haveBest && lateralGood && verticalGood && airframeFault == null;
        if (!haveBest) {
            MutableComponent aborted = Lang.tr("tune.result.aborted");
            if (airframeFault != null) {
                aborted.append(Lang.tr("tune.sep")).append(airframeFault);
            }
            resultLabel = aborted;
        } else {
            resultLabel = Lang.tr("tune.result.summary", Lang.tr(ok ? "tune.result.ok" : "tune.result.limit"),
                    Lang.num("%.1f", bestLat + bestVert), Lang.num("%.1f", bestLat), Lang.num("%.1f", bestVert),
                    Lang.num("%.2f", bestSlip), defect());
        }
        MutableComponent summary = Lang.tr("tune.final", resultLabel).append(Lang.tr("tune.final.after", iteration));
        if (noImprove > 0) {
            summary.append(Lang.tr("tune.final.no_improve", noImprove));
        }
        note(summary.append(Lang.tr("tune.final.gyro_travel", (int) gains.gyroRollAuto, (int) gains.gyroPitchAuto,
                Lang.num("%.0f", gains.deflRoll), Lang.num("%.0f", gains.deflPitch), Lang.num("%.0f", gains.deflYaw))));
    }

    private void nextCandidate(TuneCmd cmd, FlightGains gains) {
        int cat = pickCategory();
        int rung = ladder[cat];
        double before = knobValue(gains, cat, rung);
        lastChange = null;
        applyLadder(gains, cat);
        if (lastChange == null) {
            lastChange = knobName(cat, rung).append(" " + Lang.num("%.4f", before) + "→"
                    + Lang.num("%.4f", knobValue(gains, cat, rung)));
        }
        note(Lang.tr("tune.next", iteration + 1, catName(cat), lastChange));
        cmd.gainsChanged = true;
        lastCat = cat;
        lastStep = rung;
        iteration++;
        beginVerify(cmd);
    }

    private double margin() {
        return Math.max(Math.max(bestScore * (1.0 - IMPROVE_FACTOR), noiseEst * 1.2), 0.4);
    }

    private void rejectCandidate(FlightGains gains, TuneCmd cmd) {
        restoreBest(gains);
        cmd.gainsChanged = true;
        noImprove++;
        if (lastCat < 0) {
            return;
        }
        if (++noImproveCat[lastCat] >= NO_IMPROVE_CAT) {
            catExhausted[lastCat] = true;
            note(Lang.tr("tune.axis_exhausted", catName(lastCat), NO_IMPROVE_CAT));
        }
        ladderDir[lastCat] = -ladderDir[lastCat];
        knobFails[lastCat]++;
        boolean wasRewrite = (lastCat == CAT_LAT && lastStep == STEP_REWRITE_LAT)
                || (lastCat == CAT_VERT && lastStep == STEP_REWRITE_VERT);
        if (knobFails[lastCat] >= 2 || wasRewrite) {
            advanceRung(lastCat);
        }
    }

    private void retireRewriteRung() {
        if (lastCat >= 0 && ((lastCat == CAT_LAT && lastStep == STEP_REWRITE_LAT)
                || (lastCat == CAT_VERT && lastStep == STEP_REWRITE_VERT))) {
            advanceRung(lastCat);
        }
    }

    private void advanceRung(int cat) {
        ladder[cat]++;
        knobFails[cat] = 0;
        ladderDir[cat] = 1;
        if (ladder[cat] >= LADDER_LEN[cat]) {
            catExhausted[cat] = true;
        }
    }

    private static Component catName(int cat) {
        return Lang.tr(cat == CAT_LAT ? "tune.cat.lat" : cat == CAT_VERT ? "tune.cat.vert" : "tune.cat.slip");
    }

    // name of the number each rung moves kept in step with applyLadder()
    private static MutableComponent knobName(int cat, int step) {
        return Lang.tr("tune.knob." + switch (cat) {
            case CAT_LAT -> switch (step) {
                case 0 -> "att_p_roll";
                case 1 -> "aileron_travel";
                case 2 -> "bank_throttle";
                case 3 -> "bank_speed";
                case STEP_REWRITE_LAT -> "turn";
                default -> "roll_p";
            };
            case CAT_VERT -> switch (step) {
                case 0 -> "att_p_pitch";
                case 1 -> "elevator_travel";
                case 2 -> "alt_p";
                case 3 -> "pitch_balance";
                case 4 -> "energy_throttle";
                case 5 -> "speed_weight";
                case STEP_REWRITE_VERT -> "vertical";
                case 7 -> "pitch_p";
                default -> "pitch_trim";
            };
            default -> step == 0 ? "rudder_travel" : "yaw_p";
        });
    }

    private static double knobValue(FlightGains g, int cat, int step) {
        return switch (cat) {
            case CAT_LAT -> switch (step) {
                case 0 -> g.attPRoll;
                case 1 -> g.deflRoll;
                case 2 -> g.tBankThr;
                case 3 -> g.tBankSpd;
                case STEP_REWRITE_LAT -> g.turnRadius;
                default -> g.rollP;
            };
            case CAT_VERT -> switch (step) {
                case 0 -> g.attPPitch;
                case 1 -> g.deflPitch;
                case 2 -> g.tAltP;
                case 3 -> g.tPitchP;
                case 4 -> g.tThrP;
                case 5 -> g.tBalW;
                case STEP_REWRITE_VERT -> g.climbMax;
                case 7 -> g.pitchP;
                default -> Math.toDegrees(g.trimPitch);
            };
            default -> step == 0 ? g.deflYaw : g.yawP;
        };
    }

    private Component describeObserved() {
        if (report == null) {
            return Lang.tr("tune.observed.none");
        }
        return Lang.tr("tune.observed",
                Lang.num("%.0f", report.turnRadius), Lang.num("%.1f", report.turnSpeed),
                Lang.num("%.2f", report.bankSink), report.turnSamples,
                Lang.num("%.2f", report.climbAchieved), Lang.num("%.2f", report.sinkAchieved),
                Lang.num("%.1f", report.cruiseAchieved), Lang.num("%.1f", report.maxSpeed),
                Lang.num("%.0f", report.ailSat * 100.0), Lang.num("%.0f", report.elevSat * 100.0),
                Lang.num("%.0f", report.rudSat * 100.0));
    }

    private int pickCategory() {
        skipDeadRungs(CAT_VERT);   // before the rung or the exhausted flags are read
        // vertical first since a height miss trips the bank limiter and turns into lateral error
        if (!verticalGood && !catExhausted[CAT_VERT]) {
            return CAT_VERT;
        }
        int best = -1;
        double worst = -1.0;
        double[] excess = {
                lateralGood ? -1.0 : bestLat / tolLateral(),
                verticalGood ? -1.0 : bestVert / TOL_VERTICAL,
                slipGood ? -1.0 : bestSlip / TOL_SLIP,
        };
        for (int i = 0; i < 3; i++) {
            if (!catExhausted[i] && excess[i] > worst) {
                worst = excess[i];
                best = i;
            }
        }
        return best < 0 ? CAT_LAT : best;
    }

    private void skipDeadRungs(int cat) {
        while (cat == CAT_VERT && pitchWeak && ladder[cat] < LADDER_LEN[cat]
                && (ladder[cat] == 0 || ladder[cat] == 1 || ladder[cat] == 7)) {
            ladder[cat]++;
            ladderDir[cat] = 1;
            knobFails[cat] = 0;
        }
        if (ladder[cat] >= LADDER_LEN[cat]) {
            catExhausted[cat] = true;
        }
    }

    private void applyLadder(FlightGains gains, int cat) {
        int step = ladder[cat];
        double k = 1.0 + ladderDir[cat] * NUDGE_STEP;
        switch (cat) {
            case CAT_LAT -> {
                switch (step) {
                    case 0 -> gains.attPRoll *= k;
                    case 1 -> {
                        if (knobFails[cat] == 0) {
                            ladderDir[cat] = bestAilSat > 0.15 ? 1 : -1;
                        }
                        gains.deflRoll *= 1.0 + ladderDir[cat] * NUDGE_STEP;
                    }
                    // a sagging turn trips the bank limiter so turn energy is a lateral knob too
                    case 2 -> gains.tBankThr *= k;
                    case 3 -> gains.tBankSpd *= k;
                    case STEP_REWRITE_LAT -> rewriteTurn(gains);
                    default -> {
                        gains.rollP *= k;
                        gains.rollFf *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.5;
                    }
                }
            }
            case CAT_VERT -> {
                switch (step) {
                    case 0 -> gains.attPPitch *= k;
                    case 1 -> {
                        if (knobFails[cat] == 0) {
                            ladderDir[cat] = bestElevSat > 0.15 ? 1 : -1;
                        }
                        gains.deflPitch *= 1.0 + ladderDir[cat] * NUDGE_STEP;
                    }
                    case 2 -> gains.tAltP *= k;
                    case 3 -> {
                        gains.tPitchP *= k;
                        gains.tPitchI *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.7;
                    }
                    case 4 -> {
                        gains.tThrP *= k;
                        gains.tThrI *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.7;
                    }
                    case 5 -> {
                        gains.tBalW *= k;
                        gains.tSpdP *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.7;
                    }
                    case STEP_REWRITE_VERT -> rewriteVertical(gains);
                    case 7 -> {
                        gains.pitchP *= k;
                        gains.pitchFf *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.5;
                    }
                    default -> gains.trimPitch += ladderDir[cat] * Math.toRadians(0.8);
                }
            }
            default -> {
                if (step == 0) {
                    if (knobFails[cat] == 0) {
                        ladderDir[cat] = bestRudSat > 0.15 ? 1 : -1;
                    }
                    gains.deflYaw *= 1.0 + ladderDir[cat] * NUDGE_STEP;
                } else {
                    gains.yawP *= k;
                    gains.yawFf *= 1.0 + ladderDir[cat] * NUDGE_STEP * 0.5;
                }
            }
        }
        gains.sanitize();
    }

    private void rewriteTurn(FlightGains gains) {
        if (report.turnSamples >= 40 && report.turnRadius > 5.0 && report.turnSpeed > 3.0) {
            lastChange = Lang.tr("tune.rewrite.turn", Lang.num("%.0f", gains.turnRadius),
                    Lang.num("%.0f", report.turnRadius), Lang.num("%.1f", gains.turnSpeed),
                    Lang.num("%.1f", report.turnSpeed), Lang.num("%.2f", gains.bankSink),
                    Lang.num("%.2f", report.bankSink));
            gains.turnRadius = report.turnRadius;
            gains.turnSpeed = report.turnSpeed;
            gains.bankSink = report.bankSink;
        } else {
            lastChange = Lang.tr("tune.rewrite.turn_none");
        }
    }

    private void rewriteVertical(FlightGains gains) {
        lastChange = Lang.tr("tune.rewrite.vertical",
                Lang.num("%.2f", gains.climbMax), Lang.num("%.2f", report.climbMeasured && report.climbAchieved > 0.5
                        ? report.climbAchieved : gains.climbMax),
                Lang.num("%.2f", gains.sinkMax), Lang.num("%.2f", report.sinkMeasured && report.sinkAchieved > 0.5
                        ? report.sinkAchieved : gains.sinkMax),
                Lang.num("%.1f", gains.cruise),
                Lang.num("%.1f", report.cruiseAchieved > 3.0 ? report.cruiseAchieved : gains.cruise));
        if (report.climbMeasured && report.climbAchieved > 0.5) {
            gains.climbMax = report.climbAchieved;
        }
        if (report.sinkMeasured && report.sinkAchieved > 0.5) {
            gains.sinkMax = report.sinkAchieved;
        }
        if (report.cruiseAchieved > 3.0) {
            gains.cruise = report.cruiseAchieved;
        }
        if (report.maxSpeed > gains.vMax) {
            gains.vMax = report.maxSpeed;
        }
    }

    private void snapshotBest(FlightGains gains, double score) {
        CompoundTag tag = new CompoundTag();
        gains.save(tag);
        bestGains.load(tag);
        bestScore = score;
        bestLat = latRms;
        bestVert = vertRms;
        bestSlip = slipRms;
        if (report != null) {
            bestAilSat = report.ailSat;
            bestElevSat = report.elevSat;
            bestRudSat = report.rudSat;
        }
    }

    private void restoreBest(FlightGains gains) {
        CompoundTag tag = new CompoundTag();
        bestGains.save(tag);
        gains.load(tag);
    }

    private void beginVerify(TuneCmd cmd) {
        stage = STAGE_VERIFY;
        // bumped so the core clears its integrators and slew between candidates
        restarts++;
        verifyEpoch++;
        verifyPending = false;
        cmd.verifying = true;
        cmd.gyroRoll = -1;
        cmd.gyroPitch = -1;
        cmd.label = Lang.tr("tune.label.verify");
    }

    private void identifyStep(TuneCmd cmd, FlightState st, FlightGains gains, double dt, int gyroMode) {
        cmd.gyroRoll = gyroMode == 2
                ? (tunedGyroRoll > 0 ? tunedGyroRoll : provisional(false)) : -1;
        cmd.gyroPitch = pitchDynamicMode(gyroMode)
                ? (tunedGyroPitch > 0 ? tunedGyroPitch : provisional(true)) : -1;
        provisionalTrimPitch(cmd, gains);
        if (phase != prevPhase) {
            checkAirframeDrift();
            System.arraycopy(levelTrim, 0, phaseEntryTrim, 0, 3);
            System.arraycopy(levelTrimCount, 0, phaseEntryCount, 0, 3);
            if (Double.isNaN(sessionTrim0) && levelTrimCount[0] >= 20) {
                sessionTrim0 = levelTrim[0];
            }
            protHits = 0;
            ringOuterNoted = false;
            phaseRestarts = 0;
            restartsExhausted = false;
            protGrace = 4;
            protExempt = false;
            if (needsStabilizeBefore(phase)) {
                needStabilize = true;
                stableTicks = 0;
                stabilizeTotal = 0;
                stabilizeExtended = false;
            }
            prevPhase = phase;
        }
        // before the gate or a ringing loop keeps the gate shaking for its whole 45 s
        watchCascadeRinging(cmd, st, gains);
        if (needStabilize && needsStabilizeBefore(phase)) {
            if (stabilizeGate(cmd, st, gains)) {
                return;
            }
        }
        switch (phase) {
            case PH_POLARITY -> polarityPhase(cmd, st, gains, gyroMode);
            case PH_ROLL_FF -> ffPhase(cmd, st, gains, 0);
            case PH_ROLL_RELAY -> relayPhase(cmd, st, gains, 0);
            case PH_PITCH_FF -> ffPhase(cmd, st, gains, 1);
            case PH_PITCH_RELAY -> relayPhase(cmd, st, gains, 1);
            case PH_PITCH_STEP -> pitchStepPhase(cmd, st, gains);
            case PH_YAW_FF -> ffPhase(cmd, st, gains, 2);
            case PH_YAW_CHECK -> yawCheckPhase(cmd, st, gains);
            case PH_SPEED_MAX -> speedMaxPhase(cmd, st, gains);
            case PH_SPEED_GLIDE -> speedGlidePhase(cmd, st, gains, dt, gyroMode);
            case PH_TURN -> turnPhase(cmd, st, gains, dt, gyroMode);
            case PH_TRIM -> trimPhase(cmd, st, gains, dt, gyroMode);
            case PH_ALT_STEP -> altStepPhase(cmd, st, gains, gyroMode);
            case PH_BANK_COMP -> bankCompPhase(cmd, st, gains);
            case PH_GYRO_ROLL -> gyroPhase(cmd, st, gains, 0, gyroMode);
            case PH_GYRO_PITCH -> gyroPhase(cmd, st, gains, 1, gyroMode);
            default -> beginVerify(cmd);
        }
    }

    // polarity pre-phase

    private static boolean needsStabilizeBefore(int phase) {
        // pitch step and yaw check settle themselves since hot gains never let the gate calm
        return phase != PH_POLARITY && phase != PH_DONE && phase != PH_PITCH_STEP && phase != PH_YAW_CHECK;
    }

    private void polarityPhase(TuneCmd cmd, FlightState st, FlightGains gains, int gyroMode) {
        double amp = POL_AMPS[polLevel];
        cmd.label = Lang.tr("tune.label.polarity_travel", Math.min(polAxis + 1, 3), Lang.num("%.0f", amp * 100.0));
        polLastSpeed = st.speed;
        // before the guard since a wrong sign runs away wherever the cascade flies that axis
        watchCascadeRunaway(cmd, st, gains);
        if (guard(cmd, st)) {
            polWasGuarded = true;
            return;
        }
        if (polWasGuarded) {
            // no restart left so the attempt the guard broke is flown again from level
            polWasGuarded = false;
            if (polStage != POL_RELEVEL) {
                stepDownIfProbing();
                startPolarityRelevel();
            }
        }
        polTick++;
        cmd.rollCmd = 0.0;
        // level flight near where the aircraft is never the whole datum error
        cmd.altDem = st.posY + FlightState.clamp(holdAltRef - st.posY, -8.0, 8.0);
        // the untuned energy loop swings the nose so a seen level attitude is held instead
        boolean pitchProbe = polStage != POL_RELEVEL && polAxis == 1;
        if (Double.isNaN(polPitchRef)) {
            polPitchRef = FlightState.clamp(levelPitchCount >= 20 ? levelPitch : gains.trimPitch,
                    Math.toRadians(-12), Math.toRadians(12));
        }
        if (!pitchProbe) {
            polPitchRef = FlightState.clamp(polPitchRef - POL_VS_GAIN * st.climbRate * 0.05,
                    Math.toRadians(-15), Math.toRadians(15));
        }
        // the demand follows the nose in a pitch probe so the cascade takes over without a kick
        cmd.pitchCmd = pitchProbe ? st.pitch : polPitchRef;
        if (polStage == POL_RELEVEL) {
            polarityRelevel(cmd, st, gains);
            return;
        }
        for (int a = 0; a < 3; a++) {
            if (a == polAxis || (!polKnown[a] && !polCascadeOk)) {
                setAxisOverride(cmd, a, polTrim[a]);
            }
        }
        if (!Double.isNaN(polThrottle)) {
            cmd.throttle = polThrottle;
        }
        if (Math.abs(st.roll - polRoll0) > POL_SOFT_ROLL || Math.abs(st.pitch - polPitch0) > POL_SOFT_PITCH) {
            abortPolarityAttempt(st, amp);
            return;
        }
        double rate = axisRate(st, polAxis);
        // three hands-off baselines around two probes so a line through them cancels a drift
        switch (polStage) {
            case POL_BASE1 -> {
                if (polTick > 6) {
                    polBase += rate;
                    polBaseSq += rate * rate;
                    polBaseCount++;
                }
                if (polTick >= POL_BASE) {
                    startPolarityProbe(st, POL_PLUS, rate);
                }
            }
            case POL_PLUS -> {
                setAxisOverride(cmd, polAxis, polTrim[polAxis] + polStepPlus);
                if (polTick > POL_PROBE - POL_SAMPLE) {
                    polPlus += rate;
                    polPlusCount++;
                }
                if (strongProbe(st, rate - mean(polBase, polBaseCount), rate)) {
                    decideStrong(cmd, st, gains, rate - mean(polBase, polBaseCount), polStepPlus, 1.0);
                } else if (polTick >= POL_PROBE) {
                    polStage = POL_BASE2;
                    polTick = 0;
                }
            }
            case POL_BASE2 -> {
                if (polTick > 6) {
                    polBase2 += rate;
                    polBase2Count++;
                }
                if (polTick >= POL_BASE) {
                    startPolarityProbe(st, POL_MINUS, rate);
                }
            }
            case POL_MINUS -> {
                setAxisOverride(cmd, polAxis, polTrim[polAxis] - polStepMinus);
                if (polTick > POL_PROBE - POL_SAMPLE) {
                    polMinus += rate;
                    polMinusCount++;
                }
                double base = polBase2Count > 0 ? mean(polBase2, polBase2Count) : mean(polBase, polBaseCount);
                if (strongProbe(st, rate - base, rate)) {
                    decideStrong(cmd, st, gains, rate - base, polStepMinus, -1.0);
                } else if (polTick >= POL_PROBE) {
                    polStage = POL_BASE3;
                    polTick = 0;
                }
            }
            default -> {
                if (polTick > 6) {
                    polBase3 += rate;
                    polBase3Count++;
                }
                if (polTick >= POL_BASE) {
                    decidePolarity(cmd, gains, 0.5 * (polStepPlus + polStepMinus));
                }
            }
        }
    }

    // Cools the loop that is shaking the aircraft through the whole identification
    private void watchCascadeRinging(TuneCmd cmd, FlightState st, FlightGains gains) {
        if (coreRates) {
            return;
        }
        boolean grace = phase != PH_YAW_CHECK && ringGraceTick();       // the yaw check counts its own grace
        boolean phaseWatched = !grace && phase != PH_ROLL_RELAY && phase != PH_PITCH_RELAY
                && phase != PH_SPEED_GLIDE && phase != PH_GYRO_ROLL && phase != PH_GYRO_PITCH
                && phase != PH_YAW_CHECK && phase != PH_DONE;
        int trigger = -1;
        for (int a = 0; a < 3; a++) {
            double rate = axisRate(st, a);
            boolean watched = phaseWatched
                    && Math.abs(appliedSurf[a] - cascadeSurf[a]) < 1.0E-6
                    && !(a == 1 && (phase == PH_PITCH_STEP || phase == PH_ALT_STEP));
            ringWatched[a] = watched;
            if (!watched) {
                clearRing(a, rate);
                continue;
            }
            if (trackRing(a, rate, appliedSurf[a], rateDem[a]) >= 4 && trigger < 0) {
                trigger = a;
            }
        }
        if (trigger < 0) {
            return;
        }
        boolean polarity = phase == PH_POLARITY;
        int culprit = -1;
        double best = -1.0;
        double v = gains.identSpeed > 3.0 ? gains.identSpeed : st.speed;
        for (int a = 0; a < 3; a++) {
            if (!ringWatched[a] || (!polarity && ringRatio[a] < RING_RATIO)) {
                continue;
            }
            double score = ringSwing[a] * (overGained(gains, a, v) ? 1.5 : 1.0);
            if (score > best) {
                best = score;
                culprit = a;
            }
        }
        boolean stops = culprit >= 0 && ringSwing[culprit] >= 1.2;
        for (int a = 0; a < 3; a++) {
            clearRing(a, axisRate(st, a));
        }
        if (culprit < 0) {
            if (!ringOuterNoted) {
                ringOuterNoted = true;
                note(Lang.tr("tune.ring.outer", trigger + 1));
            }
            return;
        }
        if (ringCools[culprit] >= RING_COOLS_MAX) {
            if (ringCools[culprit] == RING_COOLS_MAX) {
                ringCools[culprit]++;
                note(Lang.tr("tune.ring.cool_limit", culprit + 1, RING_COOLS_MAX));
            }
            return;
        }
        ringCools[culprit]++;
        if (polarity) {
            coolAxis(cmd, gains, culprit, 0.4, Lang.tr("tune.ring.polarity"));
            return;
        }
        // a running experiment measured a shaking aircraft so it restarts but a gate just waits
        boolean inGate = needStabilize && needsStabilizeBefore(phase);
        coolAxis(cmd, gains, culprit, 0.5, Lang.tr("tune.ring.shaking",
                Lang.tr(stops ? "tune.ring.stops" : "tune.ring.fast"),
                inGate ? Component.empty() : Lang.tr("tune.ring.restart")));
        if (!inGate) {
            suspend();
        }
    }

    private int trackRing(int a, double rate, double surf, double dem) {
        ringLen[a]++;
        ringPeak[a] = Math.max(ringPeak[a], Math.abs(rate));
        ringDemPeak[a] = Math.max(ringDemPeak[a], Math.abs(dem));
        if (Math.abs(surf) >= 0.95) {
            ringSat[a] = true;
        }
        ringMin[a] = Math.min(ringMin[a], surf);
        ringMax[a] = Math.max(ringMax[a], surf);
        if (rate * ringLast[a] < 0.0) {
            boolean counts = ringPeak[a] > Math.toRadians(12.0) && (ringLen[a] <= 8 || ringSat[a]);
            double span = ringMax[a] - ringMin[a];
            double ratio = ringPeak[a] / Math.max(ringDemPeak[a], Math.toRadians(3.0));
            ringSwing[a] = counts ? 0.5 * ringSwing[a] + 0.5 * span : 0.5 * ringSwing[a];
            ringRatio[a] = counts ? 0.5 * ringRatio[a] + 0.5 * ratio : 0.5 * ringRatio[a];
            ringHalves[a] = counts ? ringHalves[a] + 1 : 0;
            ringLen[a] = 0;
            ringPeak[a] = 0.0;
            ringDemPeak[a] = 0.0;
            ringSat[a] = false;
            ringMin[a] = 9.0;
            ringMax[a] = -9.0;
        }
        if (rate != 0.0) {
            ringLast[a] = rate;
        }
        return ringHalves[a];
    }

    private void clearRing(int a, double rate) {
        ringHalves[a] = 0;
        ringLen[a] = 0;
        ringPeak[a] = 0.0;
        ringDemPeak[a] = 0.0;
        ringRatio[a] = 0.0;
        ringSat[a] = false;
        ringMin[a] = 9.0;
        ringMax[a] = -9.0;
        ringSwing[a] = 0.0;
        ringLast[a] = rate;
    }

    private boolean overGained(FlightGains gains, int axis, double speed) {
        double probe = polarityGainAt(axis, speed);
        double ff = axis == 0 ? gains.rollFf : axis == 1 ? gains.pitchFf : gains.yawFf;
        return probe > 1.0E-4 && ff * probe > 1.25;
    }

    private void coolAxis(TuneCmd cmd, FlightGains gains, int axis, double k, Component why) {
        double before;
        // the reference comes down too or the adaptor walks the loop back to where it rang
        switch (axis) {
            case 0 -> {
                before = gains.rollFf;
                gains.rollFf = Math.max(0.02, gains.rollFf * k);
                gains.rollP = Math.max(0.01, gains.rollP * k);
                gains.rollI *= k;
                gains.rollD *= k;
                if (gains.rollFfRef > 0.01) {
                    gains.rollFfRef = Math.min(gains.rollFfRef, gains.rollFf);
                }
            }
            case 1 -> {
                before = gains.pitchFf;
                gains.pitchFf = Math.max(0.02, gains.pitchFf * k);
                gains.pitchP = Math.max(0.01, gains.pitchP * k);
                gains.pitchI *= k;
                gains.pitchD *= k;
                if (gains.pitchFfRef > 0.01) {
                    gains.pitchFfRef = Math.min(gains.pitchFfRef, gains.pitchFf);
                }
            }
            default -> {
                before = gains.yawFf;
                gains.yawFf = Math.max(0.02, gains.yawFf * k);
                gains.yawP = Math.max(0.01, gains.yawP * k);
                gains.yawI *= k;
                gains.yawD *= k;
                if (gains.yawFfRef > 0.01) {
                    gains.yawFfRef = Math.min(gains.yawFfRef, gains.yawFf);
                }
            }
        }
        gains.sanitize();
        if (phase == PH_POLARITY) {
            polCascadeOk = false;
        }
        cmd.gainsChanged = true;
        ringGrace = RING_GRACE;
        double after = axis == 0 ? gains.rollFf : axis == 1 ? gains.pitchFf : gains.yawFf;
        note(Lang.tr("tune.cool", axis + 1, why, Lang.num("%.2f", before), Lang.num("%.2f", after)));
    }

    private final int[] ringHalves = new int[3];
    private final int[] ringLen = new int[3];
    private final double[] ringPeak = new double[3];
    private final double[] ringLast = new double[3];
    private final boolean[] ringSat = new boolean[3];
    private final double[] ringMin = new double[3];
    private final double[] ringMax = new double[3];
    private final double[] ringSwing = new double[3];
    private final double[] ringDemPeak = new double[3];
    private final double[] ringRatio = new double[3];
    private final boolean[] ringWatched = new boolean[3];
    private static final double RING_RATIO = 2.0;
    private boolean ringOuterNoted;
    private final int[] ringCools = new int[3];
    private static final int RING_COOLS_MAX = 4;
    // ticks after a cooling with nothing counted while the cooled loop settles
    private int ringGrace;
    private static final int RING_GRACE = 40;

    private boolean ringGraceTick() {
        if (ringGrace > 0) {
            ringGrace--;
            return true;
        }
        return false;
    }

    // Turns an axis' sign over when the cascade holding it drives it further from level
    private void watchCascadeRunaway(TuneCmd cmd, FlightState st, FlightGains gains) {
        for (int a = 0; a < 2; a++) {
            boolean cascadeFlew = Math.abs(appliedSurf[a] - cascadeSurf[a]) < 1.0E-6;
            double rate = axisRate(st, a);
            double att = axisAttitude(st, a);
            if (polKnown[a] || polFlipped[a] || !cascadeFlew) {
                polRunaway[a] = 0;
                polRunPrev[a] = rate;
                continue;
            }
            boolean growing = Math.abs(att) > Math.toRadians(10.0) && att * rate > 0.0
                    && Math.abs(rate) > Math.toRadians(15.0)
                    && rate * polRunPrev[a] > 0.0
                    && Math.abs(rate) > Math.abs(polRunPrev[a]) + Math.toRadians(1.5);
            polRunaway[a] = growing ? polRunaway[a] + 1 : 0;
            polRunPrev[a] = rate;
            if (polRunaway[a] >= 4) {
                double sign = a == 0 ? gains.rollSign : a == 1 ? gains.pitchSign : gains.yawSign;
                setSign(gains, a, -sign);
                polFlipped[a] = true;
                polRunaway[a] = 0;
                polCascadeOk = false;
                cmd.gainsChanged = true;
                note(Lang.tr("tune.polarity.runaway", a + 1, Lang.num("%.0f", Math.toDegrees(rate)),
                        Lang.num("%+.0f", -sign)));
            }
        }
    }

    private static double axisAttitude(FlightState st, int axis) {
        return axis == 0 ? st.roll : axis == 1 ? st.pitch : st.yaw;
    }

    private void startPolarityProbe(FlightState st, int stage, double rate) {
        polStage = stage;
        polTick = 0;
        polAtt0 = axisAttitude(st, polAxis);
        polStrongTicks = 0;
        polSettled = 0;
        polPrevRate = rate;
    }

    private boolean strongProbe(FlightState st, double dev, double rate) {
        double spread = 0.0;
        if (polBaseCount > 1) {
            double m = polBase / polBaseCount;
            spread = Math.sqrt(Math.max(0.0, polBaseSq / polBaseCount - m * m));
        }
        double threshold = Math.max(POL_STRONG, 6.0 * spread);
        polStrongTicks = Math.abs(dev) > threshold ? polStrongTicks + 1 : 0;
        polSettled = polTick > 3 && Math.abs(rate - polPrevRate) < Math.toRadians(0.4) ? polSettled + 1 : 0;
        polPrevRate = rate;
        if (polStrongTicks < 2) {
            return false;
        }
        double excursion = Math.abs(FlightState.wrapAngle(axisAttitude(st, polAxis) - polAtt0));
        return excursion > POL_BUDGET[polAxis] || polSettled >= 3 || polTick >= POL_PROBE;
    }

    private void decideStrong(TuneCmd cmd, FlightState st, FlightGains gains, double dev, double amp,
            double probeSign) {
        double sign = Math.signum(dev) * probeSign;
        int axisNo = polAxis + 1;
        polVerifyAxis = polAxis;
        polVerifyPitch = st.pitch;
        polVerifyLastRate = axisRate(st, polAxis);
        polVerifyPrevSign = polAxis == 0 ? gains.rollSign : polAxis == 1 ? gains.pitchSign : gains.yawSign;
        polVerifyDev = dev;
        polVerifyTicks = 0;
        setSign(gains, polAxis, sign);
        polKnown[polAxis] = true;
        polGain[polAxis] = Math.abs(dev) / Math.max(amp, 0.01);
        polGainLow[polAxis] = polSettled < 3;
        polGainSure[polAxis] = true;
        polSpeed[polAxis] = st.speed;
        cmd.gainsChanged = true;
        note(Lang.tr("tune.polarity.strong", axisNo, Lang.num("%+.0f", sign),
                Lang.num("%.1f", Math.toDegrees(Math.abs(dev))), Lang.num("%.2f", amp),
                Lang.num("%+.2f", polTrim[polAxis]), Lang.num("%.0f", Math.toDegrees(polGain[polAxis])),
                polGainLow[polAxis] ? Lang.tr("tune.polarity.or_more") : Component.empty()));
        noteAuthority(polAxis);
        provisionalGains(cmd, gains, polAxis);
        nextPolarityAxis();
    }

    private void noteAuthority(int axis) {
        double g = polGain[axis] * (polGainLow[axis] ? 1.5 : 1.0);    // a cut probe reads low
        if (g > AUTHORITY_MAX) {
            note(Lang.tr("tune.polarity.very_strong", axis + 1, Lang.num("%.0f", Math.toDegrees(g))));
        }
    }

    private double strongAxisStep(int axis, double rate) {
        double g = axis >= 0 && axis < 3 ? polGain[axis] : 0.0;
        if (!(g > 1.0E-4)) {
            return Double.MAX_VALUE;
        }
        double step = rate / g;
        if (polGainLow[axis]) {
            step *= 0.75;
        }
        return Math.max(FF_STEP_MIN, step);
    }

    private double pitchHoldScale() {
        double g = polGain[1];
        if (polGainLow[1]) {
            g *= 2.0;
        }
        return g > 0.6 ? FlightState.clamp(0.6 / g, 0.1, 1.0) : 1.0;
    }

    private static void setSign(FlightGains gains, int axis, double sign) {
        switch (axis) {
            case 0 -> gains.rollSign = sign;
            case 1 -> gains.pitchSign = sign;
            default -> gains.yawSign = sign;
        }
    }

    private void provisionalGains(TuneCmd cmd, FlightGains gains, int axis) {
        double g = polGain[axis];
        if (!(g > 1.0E-4)) {
            return;
        }
        double need = 1.0 / g;
        if (polGainLow[axis]) {
            need *= 0.5;                       // cut while still accelerating so the real gain is higher
        }
        double ffNow = axis == 0 ? gains.rollFf : axis == 1 ? gains.pitchFf : gains.yawFf;
        if (ffNow <= 2.0 * need) {
            return;
        }
        double ff = FlightState.clamp(need, 0.02, FF_MAX);
        switch (axis) {
            case 0 -> { gains.rollFf = ff; gains.rollP = ff * 0.5; gains.rollI = ff * 0.15; gains.rollD = 0.0; }
            case 1 -> { gains.pitchFf = ff; gains.pitchP = ff * 0.5; gains.pitchI = ff * 0.15; gains.pitchD = 0.0; }
            default -> { gains.yawFf = ff; gains.yawP = ff * 0.5; gains.yawI = Math.min(gains.yawI, ff * 0.15);
                         gains.yawD = 0.0; }
        }
        gains.sanitize();
        cmd.gainsChanged = true;
        note(Lang.tr("tune.polarity.hot_gains", axis + 1, Lang.num("%.1f", ffNow / need), Lang.num("%.2f", ff),
                Lang.num("%.2f", ffNow)));
    }

    private void polarityRelevel(TuneCmd cmd, FlightState st, FlightGains gains) {
        cmd.label = cmd.label.copy().append(Lang.tr("tune.label.relevel"));
        if (polVerifyAxis >= 0 && verifyStrongDecision(cmd, st, gains)) {
            return;
        }
        boolean cascadeFlew = true;
        for (int a = 0; a < 3; a++) {
            cascadeFlew &= Math.abs(appliedSurf[a] - cascadeSurf[a]) < 1.0E-6;
            polTrimEma[a] += (cascadeSurf[a] - polTrimEma[a]) * (polTick <= 1 ? 1.0 : 0.15);
        }
        boolean calm = cascadeFlew
                && Math.abs(st.roll) < Math.toRadians(10) && Math.abs(st.pitch) < Math.toRadians(15)
                && Math.abs(st.p) < POL_CALM_RATE && Math.abs(st.q) < POL_CALM_RATE
                && Math.abs(st.r) < POL_CALM_RATE;
        polCalm = calm ? polCalm + 1 : 0;
        if (calm) {
            // only the last unbroken calm stretch counts
            if (polCalm == 1) {
                java.util.Arrays.fill(polTrimSum, 0.0);
                polThrSum = 0;
                polTrimCount = 0;
            }
            for (int a = 0; a < 3; a++) {
                polTrimSum[a] += cascadeSurf[a];
            }
            polThrSum += lastThrottle;
            polTrimCount++;
        }
        if (polCalm >= 8 || polTick > POL_RELEVEL_MAX) {
            polVerifyAxis = -1;
            if (polAxis >= 3) {
                finishPolarity();
                return;
            }
            boolean settled = polCalm >= 8;
            if (settled) {
                polCascadeOk = true;
            }
            for (int a = 0; a < 3; a++) {
                polTrim[a] = FlightState.clamp(settled && polTrimCount > 0 ? polTrimSum[a] / polTrimCount
                        : polTrimEma[a], -1.0, 1.0);
            }
            polThrottle = settled && polTrimCount > 0 ? polThrSum / polTrimCount : lastThrottle;
            double amp = POL_AMPS[polLevel];
            double trim = polTrim[polAxis];
            polStepPlus = Math.min(1.0, trim + amp) - trim;
            polStepMinus = trim - Math.max(-1.0, trim - amp);
            polStage = POL_BASE1;
            polTick = 0;
            clearPolarityAccumulators();
            polRoll0 = st.roll;
            polPitch0 = st.pitch;
        }
    }

    private boolean verifyStrongDecision(TuneCmd cmd, FlightState st, FlightGains gains) {
        int axis = polVerifyAxis;
        polVerifyTicks++;
        // held at the probe's pitch and power or the energy loop grows the rate like a wrong sign
        cmd.pitchCmd = polVerifyPitch;
        if (!Double.isNaN(polThrottle)) {
            cmd.throttle = polThrottle;
        }
        double rate = axisRate(st, axis);
        boolean growing = rate * polVerifyDev > 0.0
                && Math.abs(rate) > Math.abs(polVerifyDev) * 1.5 + Math.toRadians(2.0)
                && Math.abs(rate) > Math.abs(polVerifyLastRate);
        polVerifyLastRate = rate;
        if (growing && polVerifyTicks > 4) {
            setSign(gains, axis, polVerifyPrevSign);
            polKnown[axis] = false;
            polGain[axis] = 0.0;
            cmd.gainsChanged = true;
            note(Lang.tr("tune.polarity.disturbance", axis + 1, Lang.num("%.1f", Math.toDegrees(rate))));
            polAxis = axis;
            polVerifyAxis = -1;
            startPolarityRelevel();
            return true;
        }
        if (polVerifyTicks > 15) {
            polVerifyAxis = -1;
        }
        return false;
    }

    private void abortPolarityAttempt(FlightState st, double amp) {
        polAborts++;
        boolean stepped = stepDownIfProbing();
        note(Lang.tr("tune.polarity.departed", polAxis + 1, Lang.num("%.0f", Math.toDegrees(st.roll)),
                Lang.num("%.0f", Math.toDegrees(st.pitch)), Lang.num("%.2f", amp),
                stepped ? Lang.tr("tune.polarity.smaller") : Component.empty()));
        if (polAborts > POL_ABORTS_MAX) {
            // unsettled is not weak as an axis that will not sit still has authority to spare
            polUnsettled[polAxis] = true;
            note(Lang.tr("tune.polarity.unsettled", polAxis + 1));
            nextPolarityAxis();
            return;
        }
        startPolarityRelevel();
    }

    private boolean stepDownIfProbing() {
        if ((polStage == POL_PLUS || polStage == POL_MINUS) && polLevel > 0) {
            polLevel--;
            return true;
        }
        return false;
    }

    private void startPolarityRelevel() {
        polStage = POL_RELEVEL;
        polTick = 0;
        polCalm = 0;
        clearPolarityAccumulators();
    }

    // Moves to the next axis and after the last ends the phase unless a strong check still runs
    private void nextPolarityAxis() {
        polAxis++;
        polLevel = 0;
        polAborts = 0;
        startPolarityRelevel();
        if (polAxis >= 3 && polVerifyAxis < 0) {
            finishPolarity();
        }
    }

    private void finishPolarity() {
        polVerifyAxis = -1;
        speedPass = -1;
        phase = PH_SPEED_MAX;
        startSpeedPass();
        sub = 0;
        twitchNo = 0;
    }

    private static double mean(double sum, int count) {
        return count > 0 ? sum / count : 0.0;
    }

    private static double nz(double value) {
        return Double.isNaN(value) ? 0.0 : value;
    }

    // Returns the sample standard deviation of the three baseline flights
    private static double spread(double[] v) {
        double mean = (v[0] + v[1] + v[2]) / 3.0;
        double sq = 0;
        for (double x : v) {
            sq += (x - mean) * (x - mean);
        }
        return Math.sqrt(sq / 2.0);
    }

    private void decidePolarity(TuneCmd cmd, FlightGains gains, double step) {
        double b1 = mean(polBase, polBaseCount);
        double b2 = mean(polBase2, polBase2Count);
        double b3 = mean(polBase3, polBase3Count);
        double plus = mean(polPlus, polPlusCount);
        double minus = mean(polMinus, polMinusCount);
        // sample-window centres in ticks for the three baselines and the two probes
        double tb1 = POL_BASE - POL_BASE / 4.0;
        double tb2 = POL_BASE + POL_PROBE + POL_BASE - POL_BASE / 4.0;
        double tb3 = 2 * POL_BASE + 2 * POL_PROBE + POL_BASE - POL_BASE / 4.0;
        double tp = POL_BASE + POL_PROBE - POL_SAMPLE / 2.0;
        double tm = 2 * POL_BASE + 2 * POL_PROBE - POL_SAMPLE / 2.0;
        double tMean = (tb1 + tb2 + tb3) / 3.0;
        double bMean = (b1 + b2 + b3) / 3.0;
        double sxx = (tb1 - tMean) * (tb1 - tMean) + (tb2 - tMean) * (tb2 - tMean)
                + (tb3 - tMean) * (tb3 - tMean);
        double sxy = (tb1 - tMean) * (b1 - bMean) + (tb2 - tMean) * (b2 - bMean)
                + (tb3 - tMean) * (b3 - bMean);
        double slope = sxx > 1e-9 ? sxy / sxx : 0.0;
        double resid = Math.max(Math.abs(b1 - (bMean + slope * (tb1 - tMean))),
                Math.max(Math.abs(b2 - (bMean + slope * (tb2 - tMean))),
                        Math.abs(b3 - (bMean + slope * (tb3 - tMean)))));
        double response = (plus - (bMean + slope * (tp - tMean)))
                - (minus - (bMean + slope * (tm - tMean)));
        double noise = Math.max(Math.toRadians(0.3), 2.5 * resid);
        int axisNo = polAxis + 1;
        double margin = polLevel < POL_AMPS.length - 1 ? 2.0 : 1.0;
        if (Math.abs(response) > noise * margin) {
            double sign = response >= 0 ? 1.0 : -1.0;
            setSign(gains, polAxis, sign);
            polKnown[polAxis] = true;
            // plus less minus spans twice the step
            polGain[polAxis] = Math.abs(response) / (2.0 * Math.max(step, 0.01));
            polGainLow[polAxis] = false;
            polGainSure[polAxis] = Math.abs(response) > 3.0 * noise;
            polSpeed[polAxis] = polLastSpeed;
            cmd.gainsChanged = true;
            note(Lang.tr("tune.polarity.sign_trim", axisNo, Lang.num("%+.0f", sign),
                    Lang.num("%.2f", Math.toDegrees(response)), Lang.num("%.2f", step),
                    Lang.num("%+.2f", polTrim[polAxis]), Lang.num("%.2f", Math.toDegrees(noise))));
            noteAuthority(polAxis);
            provisionalGains(cmd, gains, polAxis);
        } else if (polLevel < POL_AMPS.length - 1) {
            double need = step * 2.5 * noise / Math.max(Math.abs(response), 0.2 * noise);
            int next = polLevel + 1;
            while (next < POL_AMPS.length - 1 && POL_AMPS[next] < need) {
                next++;
            }
            polLevel = next;
            note(Lang.tr("tune.polarity.escalate_to", axisNo, Lang.num("%.2f", Math.toDegrees(response)),
                    Lang.num("%.2f", Math.toDegrees(noise)), Lang.num("%.2f", POL_AMPS[polLevel])));
            startPolarityRelevel();
            return;
        } else {
            double kept = polAxis == 0 ? gains.rollSign : polAxis == 1 ? gains.pitchSign : gains.yawSign;
            weakAxis[polAxis] = true;
            note(Lang.tr("tune.polarity.weak", axisNo, Lang.num("%.2f", Math.toDegrees(response)),
                    Lang.num("%.2f", Math.toDegrees(noise)), Lang.num("%+.0f", kept)));
        }
        nextPolarityAxis();
    }

    private void clearPolarityAccumulators() {
        polBase = 0;
        polBaseSq = 0;
        polPlus = 0;
        polMinus = 0;
        polBase2 = 0;
        polBase3 = 0;
        polBaseCount = 0;
        polPlusCount = 0;
        polMinusCount = 0;
        polBase2Count = 0;
        polBase3Count = 0;
        polStrongTicks = 0;
        polSettled = 0;
    }

    private void resetPolarity() {
        polAxis = 0;
        polLevel = 0;
        polAborts = 0;
        polWasGuarded = false;
        polVerifyAxis = -1;
        polCascadeOk = false;
        polThrottle = Double.NaN;
        polPitchRef = Double.NaN;
        java.util.Arrays.fill(polKnown, false);
        java.util.Arrays.fill(polGain, 0.0);
        java.util.Arrays.fill(polGainLow, false);
        java.util.Arrays.fill(polGainSure, false);
        java.util.Arrays.fill(polSpeed, 0.0);
        java.util.Arrays.fill(polTrim, 0.0);
        java.util.Arrays.fill(polTrimEma, 0.0);
        java.util.Arrays.fill(polFlipped, false);
        java.util.Arrays.fill(polRunaway, 0);
        java.util.Arrays.fill(polUnsettled, false);
        for (int a = 0; a < 3; a++) {
            clearRing(a, 0.0);
        }
        java.util.Arrays.fill(ringCools, 0);
        ringGrace = 0;
        startPolarityRelevel();
    }

    private void restartPolarity() {
        stepDownIfProbing();
        startPolarityRelevel();
    }

    // feed-forward identification axis 0 roll 1 pitch 2 yaw

    // the guard tripped on attitude not the floor or a suspend so the gyro sweep fails the level
    private boolean guardAttitude;

    // Pauses the experiment for a recovery and redoes it while restarts are left
    public void suspend() {
        if (stage == STAGE_IDENTIFY && sub != 3) {
            sub = 3;
            tick = 0;
            restartPending = !restartsExhausted;
            guardAttitude = false;
        }
    }

    public void protectionTripped() {
        if (stage != STAGE_IDENTIFY || protExempt || protGrace > 0) {
            return;                    // verification grades the whole system protections included
        }
        protHits++;
        if (protHits > 10) {
            // this phase provokes it every time so restarting would only loop
            protExempt = true;
            note(Lang.tr("tune.protection_exempt"));
            return;
        }
        suspend();
    }

    public int restartCount() {
        return restarts;
    }

    private void restartPhase() {
        restarts++;
        phaseRestarts++;
        protGrace = 4;      // so the protection behind this does not trip again at once
        sub = 0;
        tick = 0;
        // a restart is no phase change so the gate is armed here too
        if (needsStabilizeBefore(phase)) {
            needStabilize = true;
            stableTicks = 0;
            stabilizeTotal = 0;
            stabilizeExtended = false;
        }
        if (phaseRestarts > MAX_PHASE_RESTARTS) {
            // no clean run on this airframe so take the next as it comes rather than loop for ever
            protExempt = true;
            restartsExhausted = true;
            note(Lang.tr("tune.restarts_exhausted", phaseRestarts));
        }
        switch (phase) {
            case PH_POLARITY -> restartPolarity();
            case PH_ROLL_FF, PH_PITCH_FF, PH_YAW_FF -> {
                twitchNo = 0;
                accum = 0;
                accumCount = 0;
                ffSettled = 0;
                ffTailIdx = 0;
                clearFfSeries();
                // this phase's twitch speeds must not count twice into identSpeed
                identSpeedSum = 0;
                identSpeedCount = 0;
            }
            case PH_ROLL_RELAY, PH_PITCH_RELAY -> startRelay();
            case PH_PITCH_STEP -> startPitchTry();
            case PH_YAW_CHECK -> startYawCheck(false);
            case PH_SPEED_MAX -> startSpeedPass();
            case PH_SPEED_GLIDE -> {
                // a confirmation run re-flies the glide only and keeps the first result
                tick = 0;
                sub = 0;
                sinkSum = 0;
                sinkCount = 0;
                vMinSeen = 0;
                sinkBest = 0;
                filteredAccel = 0;
                lastSpeedSample = Double.NaN;
                decelSum = 0;
                decelCount = 0;
                decelSeen = 0;
            }
            case PH_TURN -> {
                turnRateSum = 0;
                turnSinkSum = 0;
                turnSpeedSum = 0;
                turnSamples = 0;
                turnHold = 0;
                turnRollSum = 0;
                turnRollCount = 0;
                sub = Double.isNaN(turnRadius1) ? 0 : 1;
            }
            case PH_TRIM -> {
                ptElev = 0;
                ptSpeedSum = 0;
                ptPitchSum = 0;
                ptThrSum = 0;
                ptCount = 0;
                ptSteady = 0;
                tick = 0;
            }
            case PH_ALT_STEP -> {
                asTrimCount = 0;
                startAltHalf(null, true);
            }
            case PH_BANK_COMP -> {
                bcErrSum = 0;
                bcCount = 0;
                bcWorst = 0;
                bcThrSum = 0;
            }
            case PH_GYRO_ROLL, PH_GYRO_PITCH -> startGyroLevel();
            default -> { }
        }
    }

    private void ffPhase(TuneCmd cmd, FlightState st, FlightGains gains, int axis) {
        cmd.label = Lang.tr("tune.label.ff", axisName(axis), twitchNo + 1);
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        if (sub == 0) {
            // settle until the surface and the rate hold still and that rate is the twitch's baseline
            double surfNow = cascadeSurf[axis];
            double rateNow = axisRate(st, axis);
            boolean quiet = Math.abs(surfNow - ffSettleSurf) < 0.02
                    && Math.abs(rateNow - ffSettleRate) < Math.toRadians(1.0);
            ffSettleSurf = surfNow;
            ffSettleRate = rateNow;
            ffQuiet = quiet ? ffQuiet + 1 : 0;
            if (ffQuiet >= 6) {
                ffBaseSum += rateNow;
                ffBaseCount++;
            }
            if ((tick >= SETTLE_TICKS && Math.abs(st.roll) < Math.toRadians(12) && ffQuiet >= 10)
                    || tick > 200) {
                ffBaseline[Math.min(twitchNo, 3)] = ffBaseCount > 0 ? ffBaseSum / ffBaseCount : 0.0;
                ffBaseSum = 0;
                ffBaseCount = 0;
                ffQuiet = 0;
                sub = 1;
                tick = 0;
                accum = 0;
                accumCount = 0;
                // the twitch steps around the surface needed to fly level not around neutral
                ffTrim = cascadeSurf[axis];
                double nominal = axis == 0 ? STEP_ROLL : axis == 1 ? STEP_PITCH : STEP_YAW;
                double room = Math.min(1.0 - ffTrim, 1.0 + ffTrim);
                ffStep = Math.max(0.12, Math.min(nominal, room));
                // a strong axis gets a smaller step or the nominal one spins it past the guard
                double cap = strongAxisStep(axis, FF_TWITCH_RATE[axis]);
                if (cap < ffStep) {
                    if (twitchNo == 0) {
                        note(Lang.tr("tune.ff.strong_axis", axis + 1, Lang.num("%.0f", Math.toDegrees(polGain[axis])),
                                Lang.num("%.2f", cap), Lang.num("%.2f", ffStep)));
                    }
                    ffStep = cap;
                }
                if (Math.abs(ffTrim) > 0.75 && twitchNo == 0) {
                    note(Lang.tr("tune.ff.one_sided", axis + 1, Lang.num("%+.2f", ffTrim)));
                }
            }
            return;
        }
        // twitch held until the rate stops changing as a gyroscope makes it rise then decay
        double step = (twitchNo % 2 == 0 ? 1.0 : -1.0) * ffStep;
        double commanded = FlightState.clamp(ffTrim + step, -1.0, 1.0);
        // the step really applied as the clamp can cut it differently each way
        ffApplied[Math.min(twitchNo, 3)] = commanded - ffTrim;
        setAxisOverride(cmd, axis, commanded);
        double rateNow = axisRate(st, axis);
        if (tick > 4) {
            double delta = Math.abs(rateNow - ffPrevRate);
            ffSettled = delta < Math.abs(rateNow) * 0.05 + Math.toRadians(0.4) ? ffSettled + 1 : 0;
        }
        ffPrevRate = rateNow;
        ffTail[ffTailIdx % ffTail.length] = rateNow;
        ffTailV[ffTailIdx % ffTailV.length] = st.speed;
        ffTailIdx++;
        boolean twitchDone = (ffSettled >= 6 && tick >= TWITCH_TICKS) || tick >= FF_TWITCH_MAX;
        if (twitchDone) {
            int have = Math.min(ffTailIdx, ffTail.length);
            accum = 0;
            double vSum = 0;
            for (int i = 0; i < have; i++) {
                accum += ffTail[i];
                vSum += ffTailV[i];
            }
            accumCount = have;
            ffSpeed[Math.min(twitchNo, 3)] = have > 0 ? vSum / have : st.speed;
            responses[twitchNo] = (accumCount > 0 ? accum / accumCount : 0.0)
                    - ffBaseline[Math.min(twitchNo, 3)];
            ffSettled = 0;
            ffTailIdx = 0;
            identSpeedSum += st.speed;
            identSpeedCount++;
            twitchNo++;
            sub = 0;
            tick = 0;
            if (twitchNo >= 4) {
                if (identRefSpeed < 3.0) {
                    // fixed once by the first axis and the cruise only when it was measured not a default
                    boolean cruiseReal = (cruiseMeasured || gains.tunedSpeed) && gains.cruise > 3.0;
                    identRefSpeed = cruiseReal ? gains.cruise
                            : identSpeedCount > 0 ? identSpeedSum / identSpeedCount : gains.cruise;
                }
                if (identRefSpeed > 3.0) {
                    gains.identSpeed = identRefSpeed;
                }
                double meanRate = 0;
                for (double r : responses) {
                    meanRate += Math.abs(r);
                }
                ffRate[axis] = meanRate / responses.length;
                boolean identified = applyFf(gains, axis);
                reportAsymmetry(axis);
                clearFfSeries();
                cmd.gainsChanged = true;
                twitchNo = 0;
                if (axis == 0) {
                    if (identified) {
                        phase = PH_ROLL_RELAY;
                        sizeRelayHysteresis(0);
                        startRelay();
                    } else {
                        phase = PH_PITCH_FF;
                        sub = 0;
                        tick = 0;
                    }
                } else if (axis == 1) {
                    // the pitch step flies and judges the twitch gains before the relay builds on them
                    phase = PH_PITCH_STEP;
                    psThenRelay = identified;
                    startPitchStep(gains);
                } else if (identified) {
                    phase = PH_YAW_CHECK;
                    startYawCheck(true);
                } else {
                    phase = PH_SPEED_MAX;
                    speedPass = 1;
                    startSpeedPass();
                }
            }
        }
    }

    // sanity cap only so a response at the noise floor never becomes a huge gain
    private static final double FF_MAX = 6.0;

    private void clearFfSeries() {
        java.util.Arrays.fill(ffApplied, 0.0);
        java.util.Arrays.fill(ffBaseline, 0.0);
        java.util.Arrays.fill(ffSpeed, 0.0);
        java.util.Arrays.fill(ffTailV, 0.0);
        ffBaseSum = 0;
        ffBaseCount = 0;
        ffQuiet = 0;
        ffSettleSurf = 0;
        ffSettleRate = 0;
    }

    private double twitchGain(int i) {
        double applied = ffApplied[i];
        if (Math.abs(applied) <= 0.02) {
            return Double.NaN;
        }
        // authority goes with airspeed squared so each twitch is moved to the reference speed
        double vRef = ffIdentSpeed();
        double v = ffSpeed[i];
        double scale = vRef > 3.0 && v > 3.0
                ? FlightState.clamp((vRef / v) * (vRef / v), 0.5, 2.0) : 1.0;
        return responses[i] / applied * scale;
    }

    private double ffIdentSpeed() {
        if (identRefSpeed > 3.0) {
            return identRefSpeed;
        }
        double sum = 0;
        int n = 0;
        for (double v : ffSpeed) {
            if (v > 3.0) {
                sum += v;
                n++;
            }
        }
        return n > 0 ? sum / n : 0.0;
    }

    // m/s fixed once after the first axis' twitches and used for all three
    private double identRefSpeed;

    private double polarityGainAt(int axis, double speed) {
        if (axis < 0 || axis > 2 || !polKnown[axis] || !polGainSure[axis] || !(polGain[axis] > 1.0E-4)) {
            return 0.0;
        }
        double scale = 1.0;
        if (polSpeed[axis] > 3.0 && speed > 3.0) {
            scale = FlightState.clamp((speed / polSpeed[axis]) * (speed / polSpeed[axis]), 0.5, 2.0);
        }
        return polGain[axis] * scale;
    }

    private boolean applyFf(FlightGains gains, int axis) {
        double gainSum = 0.0;
        int gainCount = 0;
        for (int i = 0; i < 4; i++) {
            double g = twitchGain(i);
            if (!Double.isNaN(g)) {
                gainSum += g;
                gainCount++;
            }
        }
        double nominal = axis == 0 ? STEP_ROLL : axis == 1 ? STEP_PITCH : STEP_YAW;
        if (gainCount == 0) {
            note(Lang.tr("tune.ff.stuck", axis + 1));
            weakAxis[axis] = true;
            return false;
        }
        double gain = gainSum / gainCount;                    // rad/s per unit of travel
        double stepAmp = nominal;
        double mean = gain * stepAmp;
        double sign = mean >= 0 ? 1.0 : -1.0;
        double magnitude = Math.abs(mean);
        boolean consistent = (responses[0] - responses[1]) * (responses[2] - responses[3]) > 0;
        if (magnitude < Math.toRadians(0.7) || (magnitude < 0.03 && !consistent)) {
            // no measurable response so the loop keeps its gains rather than fit them to the drift
            note(Lang.tr("tune.ff.no_response", axis + 1, Lang.num("%.2f", Math.toDegrees(magnitude)),
                    Lang.num("%.1f", stepAmp)));
            weakAxis[axis] = true;
            return false;
        }
        double ffRaw = 1.0 / Math.abs(gain);
        // yaw capped by the probe when twitches read 1.6x weaker as a slow yaw swing skews them
        double probeGain = axis == 2 ? polarityGainAt(axis, ffIdentSpeed()) : 0.0;
        if (probeGain > 1.0E-4 && 1.0 / probeGain < ffRaw / 1.6) {
            note(Lang.tr("tune.ff.probe_cap", axis + 1, Lang.num("%.0f", Math.toDegrees(Math.abs(gain))),
                    Lang.num("%.0f", Math.toDegrees(probeGain)), Lang.num("%.2f", ffRaw),
                    Lang.num("%.2f", 1.0 / probeGain)));
            ffRaw = 1.0 / probeGain;
        }
        double polaritySign = axis == 0 ? gains.rollSign : axis == 1 ? gains.pitchSign : gains.yawSign;
        if (polKnown[axis] && polGainSure[axis] && sign != polaritySign) {
            // a sign the probe settled beyond doubt stands against the twitches
            note(Lang.tr("tune.ff.sign_kept", axis + 1, Lang.num("%+.0f", sign), Lang.num("%+.0f", polaritySign)));
            sign = polaritySign;
        }
        double ff = FlightState.clamp(ffRaw, 0.02, FF_MAX);
        double fullTravelDegS = Math.toDegrees(Math.abs(gain));
        if (ffRaw > FF_MAX) {
            note(Lang.tr("tune.ff.clipped", axis + 1, Lang.num("%.1f", fullTravelDegS),
                    Lang.num("%.1f", ffRaw), Lang.num("%.1f", FF_MAX)));
        } else if (ffRaw > 2.0) {
            note(Lang.tr("tune.ff.low_authority", axis + 1, Lang.num("%.1f", fullTravelDegS),
                    Lang.num("%.2f", ff)));
        }
        switch (axis) {
            case 0 -> { gains.rollSign = sign; gains.rollFf = ff; gains.rollP = ff * 0.8;
                        gains.rollFfRef = ff; }
            case 1 -> { gains.pitchSign = sign; gains.pitchFf = ff; gains.pitchP = ff * 0.8;
                        gains.pitchFfRef = ff; }
            default -> { gains.yawSign = sign; gains.yawFf = ff; gains.yawP = ff * 0.8;
                         gains.yawI = 0.05; gains.yawFfRef = ff; }
        }
        gains.sanitize();
        return true;
    }

    private void reportAsymmetry(int axis) {
        boolean havePlus = !Double.isNaN(twitchGain(0)) || !Double.isNaN(twitchGain(2));
        boolean haveMinus = !Double.isNaN(twitchGain(1)) || !Double.isNaN(twitchGain(3));
        if (!havePlus || !haveMinus) {
            asymmetry[axis] = 1.0;
            note(Lang.tr("tune.ff.one_direction", axis + 1));
            return;
        }
        double plus = (responses[0] + responses[2]) * 0.5;
        double minus = (responses[1] + responses[3]) * 0.5;
        // compared as gains since unequal travel is no asymmetry of the airframe
        double gPlus = 0.5 * (nz(twitchGain(0)) + nz(twitchGain(2)));
        double gMinus = 0.5 * (nz(twitchGain(1)) + nz(twitchGain(3)));
        double a = Math.abs(gPlus) * (axis == 0 ? STEP_ROLL : axis == 1 ? STEP_PITCH : STEP_YAW);
        double b = Math.abs(gMinus) * (axis == 0 ? STEP_ROLL : axis == 1 ? STEP_PITCH : STEP_YAW);
        Component name = axisName(axis);
        double big = Math.max(a, b);
        if (big < Math.toRadians(1.5)) {
            asymmetry[axis] = 1.0;
            return;
        }
        if (plus * minus > 0) {
            asymmetry[axis] = 99.0;
            note(Lang.tr("tune.ff.asym_dead", name, Lang.num("%.1f", Math.toDegrees(plus)),
                    Lang.num("%.1f", Math.toDegrees(minus))));
            airframeFault = Lang.tr("tune.fault.side_dead", name);
            airframeFaultAxis = axis;
            return;
        }
        double ratio = big / Math.max(Math.min(a, b), 1.0E-6);
        asymmetry[axis] = ratio;
        if (ratio > 2.2) {
            note(Lang.tr("tune.ff.asym", name, Lang.num("%.1f", ratio), Lang.num("%.1f", Math.toDegrees(a)),
                    Lang.num("%.1f", Math.toDegrees(b))));
            if (airframeFault == null) {
                airframeFault = Lang.tr("tune.fault.asym", name, Lang.num("%.1f", ratio));
                airframeFaultAxis = axis;
            }
        }
    }

    // yaw check

    private void yawCheckPhase(TuneCmd cmd, FlightState st, FlightGains gains) {
        cmd.label = Lang.tr("tune.label.yaw_check",
                Lang.tr(sub == 0 ? "tune.yaw_check.settle" : ycDir > 0 ? "tune.yaw_check.kick_right"
                        : "tune.yaw_check.kick_left"),
                ycTry + 1, YC_TRIES_MAX);
        // bounded as a whole or a kick that upsets it every time is flown for ever
        if (++ycTotal > YC_TOTAL_MAX) {
            note(Lang.tr("tune.yaw_check.timeout", YC_TOTAL_MAX / 20, Lang.num("%.2f", gains.yawFf),
                    Lang.num("%.2f", gains.yawP)));
            finishYawCheck(gains, null);
            return;
        }
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        cmd.altDem = st.posY + FlightState.clamp(holdAltRef - st.posY, -8.0, 8.0);
        if (ringGraceTick()) {
            clearRing(2, st.r);
            ycStopFlips = 0;
            ycLastStop = 0;
        }
        // ringing about a calm demand as following a swinging one is not this loop's doing
        boolean ringing = trackRing(2, st.r, appliedSurf[2], rateDem[2]) >= 4 && ringRatio[2] >= 1.5;
        // stop to stop flips each within 1.5 s so a rudder pinned once per kick does not count
        ycSinceFlip++;
        if (Math.abs(appliedSurf[2]) >= 0.95) {
            int side = appliedSurf[2] > 0.0 ? 1 : -1;
            if (ycLastStop == -side) {
                ycStopFlips = ycSinceFlip <= 30 ? ycStopFlips + 1 : 1;
                ycSinceFlip = 0;
            }
            ycLastStop = side;
        }
        if (ringing || ycStopFlips >= 3) {
            yawCheckHot(cmd, st, gains, Lang.tr(ringing ? "tune.yaw_check.ringing" : "tune.yaw_check.stops"));
            return;
        }
        switch (sub) {
            case 0 -> {
                cmd.rollCmd = 0.0;
                boolean calm = Math.abs(st.roll) < Math.toRadians(5) && Math.abs(st.p) < Math.toRadians(4)
                        && Math.abs(st.r) < Math.toRadians(3) && Math.abs(st.sideslip) < 0.03;
                ycCalm = calm ? ycCalm + 1 : 0;
                if (ycCalm >= 20 || tick > YC_SETTLE_MAX) {
                    sub = 1;
                    tick = 0;
                    ycCalm = 0;
                }
            }
            case 1 -> {
                cmd.rollCmd = ycDir * YC_BANK;
                cmd.freeBank = true;
                if (Math.abs(st.roll) > YC_BANK * 0.85 || tick > 60) {
                    sub = 2;
                    tick = 0;
                }
            }
            default -> {
                cmd.rollCmd = 0.0;
                if (tick >= YC_WATCH) {
                    if (ycDir > 0) {
                        ycDir = -1;
                        sub = 0;
                        tick = 0;
                    } else {
                        finishYawCheck(gains, Lang.tr("tune.yaw_check.calm"));
                    }
                }
            }
        }
    }

    private void yawCheckHot(TuneCmd cmd, FlightState st, FlightGains gains, Component why) {
        clearRing(2, st.r);
        ycStopFlips = 0;
        ycLastStop = 0;
        if (ycTry + 1 >= YC_TRIES_MAX) {
            note(Lang.tr("tune.yaw_check.gave_up", ycTry, why, Lang.num("%.2f", gains.yawFf),
                    Lang.num("%.2f", gains.yawP)));
            finishYawCheck(gains, null);
            return;
        }
        ycTry++;
        coolAxis(cmd, gains, 2, 0.6, Lang.tr("tune.yaw_check.hot", why));
        sub = 0;
        tick = 0;
        ycCalm = 0;
        ycDir = 1;
    }

    private void finishYawCheck(FlightGains gains, Component verdict) {
        if (verdict != null) {
            note(Lang.tr("tune.yaw_check.result",
                    ycTry == 0 ? verdict : Lang.tr("tune.yaw_check.after_cooling", verdict),
                    Lang.num("%.2f", gains.yawFf), Lang.num("%.2f", gains.yawP)));
        }
        phase = PH_SPEED_MAX;
        speedPass = 1;
        startSpeedPass();
    }

    private void startYawCheck(boolean fresh) {
        sub = 0;
        tick = 0;
        ycCalm = 0;
        ycDir = 1;
        ycStopFlips = 0;
        ycLastStop = 0;
        clearRing(2, 0.0);
        if (fresh) {
            ycTry = 0;
            ycTotal = 0;
        }
    }

    private int ycTry, ycDir = 1, ycCalm, ycStopFlips, ycLastStop, ycSinceFlip, ycTotal;
    private static final int YC_TRIES_MAX = 5, YC_SETTLE_MAX = 200, YC_WATCH = 140, YC_TOTAL_MAX = 3600;
    private static final double YC_BANK = Math.toRadians(30);

    // relay oscillation axis 0 roll 1 pitch

    private void sizeRelayHysteresis(int axis) {
        double measured = axis >= 0 && axis < 3 ? ffRate[axis] : 0.0;
        // a tenth of the axis response within 0.5 to 2 deg/s as a wide band reads ku low
        relayHyst = measured > Math.toRadians(0.5)
                ? FlightState.clamp(measured * 0.10, Math.toRadians(0.5), Math.toRadians(2.0))
                : Math.toRadians(2.0);
    }

    private double relayHyst = RELAY_HYST;

    private void startRelay() {
        sub = 0;
        tick = 0;
        switches = 0;
        // the settle below shares the quiet-detector state with the feed-forward settle
        ffQuiet = 0;
        ffSettleSurf = 0;
        ffSettleRate = 0;
        java.util.Arrays.fill(halfBySign, 0.0);
        java.util.Arrays.fill(ampBySign, 0.0);
        java.util.Arrays.fill(countBySign, 0);
        relaySign = 1;
        ticksSinceSwitch = 0;
        halfPeriodSum = 0;
        halfPeriodCount = 0;
        ampPeak = 0;
        ampSum = 0;
        ampCount = 0;
        relayTicks = 0;
    }

    private void relayPhase(TuneCmd cmd, FlightState st, FlightGains gains, int axis) {
        cmd.label = Lang.tr("tune.label.pid", axisName(axis), Math.min(switches, RELAY_SWITCHES_NEED),
                RELAY_SWITCHES_NEED);
        if (guard(cmd, st)) {
            return;
        }
        relayTicks++;
        if (relayTicks > RELAY_TIMEOUT) {
            finishRelay(gains, axis, false);
            cmd.gainsChanged = true;
            return;
        }
        if (sub == 0) {
            tick++;
            double surfNow = cascadeSurf[axis];
            double rateNow = axisRate(st, axis);
            boolean quiet = Math.abs(surfNow - ffSettleSurf) < 0.02
                    && Math.abs(rateNow - ffSettleRate) < Math.toRadians(1.0);
            ffSettleSurf = surfNow;
            ffSettleRate = rateNow;
            ffQuiet = quiet ? ffQuiet + 1 : 0;
            if ((tick >= SETTLE_TICKS && ffQuiet >= 8) || tick > 200) {
                ffQuiet = 0;
                sub = 2;
                tick = 0;
                // bang around the level trim within the travel left either side
                relayTrim = cascadeSurf[axis];
                relayAmp = Math.max(0.10,
                        Math.min(RELAY_AMP, Math.min(1.0 - relayTrim, 1.0 + relayTrim)));
                // a strong axis gets a bang sized from its feed-forward and ku holds at any amplitude
                double ff = axis == 0 ? gains.rollFf : gains.pitchFf;
                double cap = ff > 1.0E-4 ? Math.max(RELAY_AMP_MIN, RELAY_RATE * ff) : Double.MAX_VALUE;
                if (cap < relayAmp) {
                    relayAmp = cap;
                }
            }
            return;
        }
        double rate = axisRate(st, axis);
        double axisSign = axis == 0 ? gains.rollSign : gains.pitchSign;
        if (relaySign > 0 && rate > relayHyst) {
            relayFlip(-1);
        } else if (relaySign < 0 && rate < -relayHyst) {
            relayFlip(1);
        }
        ticksSinceSwitch++;
        ampPeak = Math.max(ampPeak, Math.abs(rate));
        setAxisOverride(cmd, axis, FlightState.clamp(
                relayTrim + relaySign * relayAmp * axisSign, -1.0, 1.0));
        if (switches >= RELAY_SWITCHES_SKIP + RELAY_SWITCHES_NEED) {
            finishRelay(gains, axis, true);
            cmd.gainsChanged = true;
        }
    }

    private void relayFlip(int newSign) {
        if (switches > RELAY_SWITCHES_SKIP) {
            halfPeriodSum += ticksSinceSwitch;
            halfPeriodCount++;
            ampSum += ampPeak;
            ampCount++;
            // also split by surface direction as the ku formula assumes a symmetric swing
            int s = relaySign > 0 ? 0 : 1;
            halfBySign[s] += ticksSinceSwitch;
            ampBySign[s] += ampPeak;
            countBySign[s]++;
        }
        relaySign = newSign;
        switches++;
        ticksSinceSwitch = 0;
        ampPeak = 0;
    }

    private final double[] halfBySign = new double[2];
    private final double[] ampBySign = new double[2];
    private final int[] countBySign = new int[2];

    private double relayAsymmetry() {
        if (countBySign[0] < 2 || countBySign[1] < 2) {
            return 99.0;
        }
        double t0 = halfBySign[0] / countBySign[0];
        double t1 = halfBySign[1] / countBySign[1];
        double a0 = ampBySign[0] / countBySign[0];
        double a1 = ampBySign[1] / countBySign[1];
        double rt = Math.max(t0, t1) / Math.max(Math.min(t0, t1), 1.0E-6);
        double ra = Math.max(a0, a1) / Math.max(Math.min(a0, a1), 1.0E-9);
        return Math.max(rt, ra);
    }

    private void finishRelay(FlightGains gains, int axis, boolean measured) {
        Component name = Lang.tr(axis == 0 ? "tune.axis_of.roll" : "tune.axis_of.pitch");
        boolean synthesized = false;
        if (!measured) {
            note(Lang.tr("tune.relay.timeout", name, switches, Lang.num("%.0f", RELAY_TIMEOUT / 20.0)));
        }
        if (measured && halfPeriodCount >= 3 && ampCount >= 3) {
            double tu = 2.0 * (halfPeriodSum / halfPeriodCount) * 0.05;   // seconds
            double amp = ampSum / ampCount;                                // rad/s
            note(Lang.tr("tune.relay.measured", name, Lang.num("%.2f", tu), Lang.num("%.1f", Math.toDegrees(amp))));
            // the swing only has to beat the hysteresis that drove it
            double ampGate = Math.max(Math.toRadians(0.5), relayHyst * 0.8);
            if (amp <= ampGate || tu <= 0.1) {
                note(Lang.tr("tune.relay.weak", name, Lang.num("%.1f", Math.toDegrees(amp)),
                        Lang.num("%.1f", Math.toDegrees(ampGate))));
            }
            double asym = relayAsymmetry();
            if (amp > ampGate && tu > 0.1 && asym > 2.0) {
                note(Lang.tr("tune.relay.asym", name, Lang.num("%.1f", asym)));
            }
            if (amp > ampGate && tu > 0.1 && asym <= 2.0) {
                double ku = 4.0 * relayAmp / (Math.PI * amp);
                // Tyreus-Luyben damps better than Ziegler-Nichols with slow servos
                double kp = 0.31 * ku;
                double ki = kp / (2.2 * tu);
                double kd = kp * tu / 6.3;
                // attitude P from the period about 4x slower than the rate loop so they do not fight
                double attP = FlightState.clamp(1.6 / tu, 0.8, 3.0);
                if (kp > 6.0 || ki > 3.0 || kd > 0.8) {
                    note(Lang.tr("tune.relay.clip", name, Lang.num("%.2f", kp), Lang.num("%.2f", ki),
                            Lang.num("%.3f", kd)));
                }
                // the relay reads low so it may refine the FF-based P but not cut it below 0.6 of it
                double pFloor = 0.6 * 0.8 * (axis == 0 ? gains.rollFf : gains.pitchFf);
                if (axis == 0) {
                    gains.rollP = Math.max(kp, pFloor); gains.rollI = ki; gains.rollD = kd;
                    gains.attPRoll = attP;
                } else {
                    psPreRelayAttP = gains.attPPitch;
                    psPreRelayI = gains.pitchI;
                    psRelayUndo = true;
                    gains.pitchP = Math.max(kp, pFloor); gains.pitchI = ki; gains.pitchD = kd;
                    // 2.0 at most as a hotter gain cycles under the energy loop's throttle on a high thrust line
                    gains.attPPitch = FlightState.clamp(attP, 0.8, 2.0);
                }
                gains.sanitize();
                synthesized = true;
            }
        }
        sub = 0;
        tick = 0;
        twitchNo = 0;
        if (axis == 0) {
            phase = PH_PITCH_FF;
        } else if (synthesized) {
            // the relay rewrote the PID and attitude gain so fly the step again on them
            phase = PH_PITCH_STEP;
            psThenRelay = false;
            startPitchStep(gains);
        } else {
            phase = PH_YAW_FF;
        }
    }

    // pitch loop attitude step response

    // the twitch misreads pitch so its gains are flown in attitude steps and scaled until clean
    private static final double PITCH_STEP = Math.toRadians(4.0);
    private static final int PS_HOLD = 60, PS_BACK = 40;
    private static final int PS_TRIES = 7;
    private int psTry;
    private double psBase, psThr, psBaseSum, psThrSum;
    private int psBaseCount, psQuiet;
    private final int[] psRise = new int[2];
    private final double[] psOver = new double[2];
    private final double[] psTail = new double[2];
    private final int[] psRing = new int[2];
    private double psTailSum, psSwing;
    private int psTailCount, psSide, psSat, psTicks;
    private int psOscHalves, psOscLen;
    private boolean psOscSat;
    private double psOscPeak, psOscLastQ, psOscPeak1, psOscPeak2;
    private boolean psOscSustained;
    private double psHoldPitch = Double.NaN, psHoldThr, psThrEma;
    private double psBestScore = Double.MAX_VALUE, psBestFf, psBestP, psBestD;
    private boolean psBestReached;
    private double psHotFf;
    private boolean psThenRelay;
    private boolean psSettleFailed;
    private boolean psRelayUndo;
    private double psPreRelayAttP, psPreRelayI;

    private void startPitchStep(FlightGains gains) {
        psTry = 0;
        psBestScore = Double.MAX_VALUE;
        psBestFf = gains.pitchFf;
        psBestP = gains.pitchP;
        psBestD = gains.pitchD;
        psBestReached = false;
        psHotFf = 0;
        startPitchTry();
    }

    private void startPitchTry() {
        sub = 0;
        tick = 0;
        psSettleFailed = false;
        psOscHalves = 0;
        psOscPeak = 0;
        psOscLastQ = 0;
        psOscPeak1 = 0;
        psOscPeak2 = 0;
        psOscSustained = false;
        psHoldPitch = Double.NaN;
        psThrEma = lastThrottle;
        psOscLen = 0;
        psOscSat = false;
        psQuiet = 0;
        psBaseSum = 0;
        psThrSum = 0;
        psBaseCount = 0;
        psSat = 0;
        psTicks = 0;
        for (int i = 0; i < 2; i++) {
            psRise[i] = -1;
            psOver[i] = 0;
            psTail[i] = 1.0;
            psRing[i] = 0;
        }
        startPitchHalf();
    }

    private void startPitchHalf() {
        psTailSum = 0;
        psTailCount = 0;
        psSwing = 0;
        psSide = 0;
    }

    private void pitchStepPhase(TuneCmd cmd, FlightState st, FlightGains gains) {
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        cmd.rollCmd = 0.0;
        if (sub == 0) {
            cmd.label = Lang.tr("tune.label.pitch_step_settle", psTry + 1, PS_TRIES);
            psThrEma += (lastThrottle - psThrEma) * 0.05;
            if (tick > 300) {
                // after 15 s hold trimPitch at steady power since TECS alone can swing the nose
                if (Double.isNaN(psHoldPitch)) {
                    psHoldPitch = gains.trimPitch;
                    psHoldThr = psThrEma;
                }
                cmd.pitchCmd = psHoldPitch;
                cmd.throttle = psHoldThr;
            }
            // ringing is the rate swinging around its demand not a swinging demand followed
            double q = st.q - rateDem[1];
            psOscPeak = Math.max(psOscPeak, Math.abs(q));
            psOscLen++;
            if (Math.abs(appliedSurf[1]) >= 0.95) {
                psOscSat = true;
            }
            if (q != 0.0 && psOscLastQ != 0.0 && Math.signum(q) != Math.signum(psOscLastQ)) {
                // under TECS only a fast swing or one at the stops counts and after 15 s any swing
                boolean counts = tick > 300 || psOscLen <= 8 || psOscSat;
                psOscSat = false;
                if (psOscPeak > Math.toRadians(6.0) && counts) {
                    psOscHalves++;
                    if (psOscHalves >= 4 && psOscPeak >= 0.85 * psOscPeak2) {
                        psOscSustained = true;
                    }
                } else {
                    psOscHalves = 0;
                }
                psOscPeak2 = psOscPeak1;
                psOscPeak1 = psOscPeak;
                psOscPeak = 0;
                psOscLen = 0;
            }
            psOscLastQ = q;
            boolean quiet = Math.abs(st.q) < Math.toRadians(2.5) && Math.abs(st.roll) < Math.toRadians(8);
            boolean nearDatum = Double.isNaN(holdAltRef) || Math.abs(st.posY - holdAltRef) < 20.0 || tick > 300;
            psQuiet = quiet ? psQuiet + 1 : 0;
            if (psQuiet > 10 && nearDatum) {
                psBaseSum += st.pitch;
                psThrSum += lastThrottle;
                psBaseCount++;
            }
            if (psBaseCount >= 20) {
                psBase = psBaseSum / psBaseCount;
                psThr = psThrSum / psBaseCount;
                sub = 1;
                tick = 0;
                startPitchHalf();
            } else if (psOscSustained || tick > 600) {
                psSettleFailed = true;
                judgePitchStep(cmd, gains);
            }
            return;
        }
        cmd.throttle = psThr;                 // the energy loop stays out of the pitch judged here
        if (sub == 1 || sub == 2) {
            int half = sub - 1;
            double dir = half == 0 ? 1.0 : -1.0;
            cmd.pitchCmd = psBase + dir * PITCH_STEP;
            cmd.label = Lang.tr("tune.label.pitch_step", Lang.tr(half == 0 ? "tune.dir.up" : "tune.dir.down"),
                    psTry + 1, PS_TRIES);
            double progress = (st.pitch - psBase) * dir / PITCH_STEP;
            psTicks++;
            if (Math.abs(appliedSurf[1]) >= 0.95) {
                psSat++;
            }
            if (psRise[half] < 0 && progress >= 0.8) {
                psRise[half] = tick;
            }
            if (psRise[half] >= 0) {
                double err = progress - 1.0;
                psOver[half] = Math.max(psOver[half], err);
                int side = err >= 0 ? 1 : -1;
                if (psSide != 0 && side != psSide) {
                    if (psSwing > 0.15) {
                        psRing[half]++;
                    }
                    psSwing = 0;
                }
                psSwing = Math.max(psSwing, Math.abs(err));
                psSide = side;
            }
            if (tick > PS_HOLD - 20) {
                psTailSum += Math.abs(progress - 1.0);
                psTailCount++;
            }
            if (tick >= PS_HOLD) {
                psTail[half] = psTailCount > 0 ? psTailSum / psTailCount : 1.0;
                sub = half == 0 ? 2 : 4;
                tick = 0;
                startPitchHalf();
            }
            return;
        }
        cmd.label = Lang.tr("tune.label.pitch_step_back");
        cmd.pitchCmd = psBase;
        if (tick >= PS_BACK) {
            judgePitchStep(cmd, gains);
        }
    }

    private void judgePitchStep(TuneCmd cmd, FlightGains gains) {
        double rise = 0.0;
        boolean reachedBoth = true;
        for (int i = 0; i < 2; i++) {
            if (psRise[i] < 0) {
                reachedBoth = false;
                rise = Math.max(rise, PS_HOLD / 20.0);
            } else {
                rise = Math.max(rise, psRise[i] / 20.0);
            }
        }
        double over = Math.max(psOver[0], psOver[1]);
        int ring = Math.max(psRing[0], psRing[1]);
        double tail = Math.max(psTail[0], psTail[1]);
        double sat = psTicks > 0 ? (double) psSat / psTicks : 0.0;
        // a big overshoot is too hot after a quick rise and lazy after a slow one
        boolean hotOvershoot = over > 0.30 && rise <= 1.0;
        boolean hot = psSettleFailed || hotOvershoot || ring >= 2 || sat > 0.30;
        boolean lazyOvershoot = !hot && over > 0.30;
        boolean slow = !hot && (((!reachedBoth || rise > 1.5) && over < 0.10 && ring == 0) || lazyOvershoot);
        boolean pinned = slow && sat > 0.15;
        double ff = gains.pitchFf;
        if (!hot) {
            double score = rise + 2.0 * over + 0.6 * ring + 3.0 * tail + 2.0 * sat;
            if (score < psBestScore) {
                psBestScore = score;
                psBestFf = ff;
                psBestP = gains.pitchP;
                psBestD = gains.pitchD;
                psBestReached = reachedBoth;
            }
        }
        if (hot && psRelayUndo && psTry + 1 < PS_TRIES
                && (gains.attPPitch > psPreRelayAttP * 1.05 || gains.pitchI > psPreRelayI * 1.05)) {
            psRelayUndo = false;
            note(Lang.tr("tune.pitch_step.relay_undo", psTry + 1, Lang.num("%.2f", gains.attPPitch),
                    Lang.num("%.2f", Math.min(gains.attPPitch, psPreRelayAttP)), Lang.num("%.2f", gains.pitchI),
                    Lang.num("%.2f", Math.min(gains.pitchI, psPreRelayI)), Lang.num("%.2f", ff),
                    Lang.num("%.2f", gains.pitchP)));
            gains.attPPitch = Math.min(gains.attPPitch, psPreRelayAttP);
            gains.pitchI = Math.min(gains.pitchI, psPreRelayI);
            gains.sanitize();
            cmd.gainsChanged = true;
            psTry++;
            restarts++;
            startPitchTry();
            return;
        }
        double k = 1.0;
        Component verdict;
        if (hot) {
            psHotFf = psHotFf > 0 ? Math.min(psHotFf, ff) : ff;
            k = 0.6;
            verdict = Lang.tr("tune.pitch_step.ringing");
        } else if (slow && !pinned) {
            double next = Math.min(ff * 1.35, psHotFf > 0 ? 0.7 * psHotFf : FF_MAX);
            if (next > ff * 1.02) {
                k = next / ff;
                verdict = Lang.tr(lazyOvershoot ? "tune.pitch_step.sluggish_overshoot" : "tune.pitch_step.sluggish");
            } else {
                verdict = Lang.tr("tune.pitch_step.sluggish_capped");
            }
        } else {
            verdict = Lang.tr(pinned ? "tune.pitch_step.pinned" : "tune.pitch_step.clean");
        }
        if (psSettleFailed) {
            note(Lang.tr("tune.pitch_step.unsettled", psTry + 1, Lang.num("%.2f", ff),
                    Lang.num("%.2f", gains.pitchP), verdict));
        } else {
            note(Lang.tr("tune.pitch_step.result", psTry + 1, Lang.num("%.0f", over * 100.0), ring,
                    Lang.num("%.1f", rise), reachedBoth ? Component.empty() : Lang.tr("tune.pitch_step.not_reached"),
                    Lang.num("%.0f", sat * 100.0), Lang.num("%.2f", ff), Lang.num("%.2f", gains.pitchP), verdict));
        }
        psTry++;
        boolean last = k == 1.0 || psTry >= PS_TRIES;
        if (!last || (k < 1.0 && psBestScore == Double.MAX_VALUE)) {
            // when every try rang the last cut stays rather than the set that rang
            gains.pitchFf = FlightState.clamp(ff * k, 0.05, FF_MAX);
            gains.pitchP = Math.max(0.02, gains.pitchP * k);
            gains.pitchD *= k;
            gains.sanitize();
            cmd.gainsChanged = true;
        }
        if (last) {
            finishPitchStep(cmd, gains);
            return;
        }
        restarts++;                           // the core resets its loops for a fresh step response
        startPitchTry();
    }

    private void finishPitchStep(TuneCmd cmd, FlightGains gains) {
        boolean found = psBestScore < Double.MAX_VALUE;
        if (found) {
            gains.pitchFf = psBestFf;
            gains.pitchP = psBestP;
            gains.pitchD = psBestD;
        }
        gains.pitchFfRef = gains.pitchFf;
        gains.sanitize();
        cmd.gainsChanged = true;
        note(Lang.tr("tune.pitch_step.accepted", Lang.num("%.2f", gains.pitchFf), Lang.num("%.2f", gains.pitchP),
                Lang.num("%.3f", gains.pitchD),
                found ? Component.empty() : Lang.tr("tune.pitch_step.no_clean")));
        if (found && psBestReached && airframeFaultAxis == 1) {
            note(Lang.tr("tune.pitch_step.fault_cleared"));
            airframeFault = null;
            airframeFaultAxis = -1;
        }
        sub = 0;
        tick = 0;
        twitchNo = 0;
        if (psThenRelay) {
            psThenRelay = false;
            phase = PH_PITCH_RELAY;
            sizeRelayHysteresis(1);
            startRelay();
        } else {
            phase = PH_YAW_FF;
        }
    }

    // speed envelope

    private void startSpeedPass() {
        tick = 0;
        vMaxSeen = 0;
        vMaxAnySeen = 0;
        vMaxClimbSeen = 0;
        vMinSeen = 0;
        accelSeen = 0;
        decelSeen = 0;
        filteredAccel = 0;
        lastSpeedSample = Double.NaN;
        accelSum = 0;
        decelSum = 0;
        accelCount = 0;
        decelCount = 0;
        sinkSum = 0;
        sinkCount = 0;
        sinkBest = 0;
        sinkBestPitch = Math.toRadians(-3.0);
        glideRun = 0;
        glideRetries = 0;
        sweepIdx = 0;
        sweepBest = -99.0;
        sweepSum = 0;
        sweepPitchSum = 0;
        sweepCount = 0;
        sweepAchCount = 0;
    }

    // degrees at full throttle from nose-down since a lift-patched wing can climb best there
    private static final double[] CLIMB_SWEEP_DEG = {-8, -3, 2, 7, 12, 18};
    private static final int CLIMB_STEP_SETTLE = 16, CLIMB_STEP_MEASURE = 26;
    private static final int CLIMB_SETTLE_MAX = 90;

    private void speedMaxPhase(TuneCmd cmd, FlightState st, FlightGains gains) {
        cmd.throttle = 1.0;
        cmd.rollCmd = 0.0;
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        // samples only wings level since a bank steals climb and fakes acceleration
        boolean level = Math.abs(st.roll) < Math.toRadians(7);
        if (!Double.isNaN(lastSpeedSample)) {
            filteredAccel += ((st.speed - lastSpeedSample) / 0.05 - filteredAccel) * 0.2;
        }
        lastSpeedSample = st.speed;

        if (sub == 0) {
            cmd.label = Lang.tr("tune.label.accel");
            // altitude hold not pitch 0 so Vmax is a level number
            cmd.pitchCmd = Double.NaN;
            if (level && Math.abs(st.climbRate) < 1.2 && Math.abs(filteredAccel) < 0.2) {
                vMaxSeen = Math.max(vMaxSeen, st.speed);
            }
            if (level && st.climbRate >= 0.0) {
                vMaxClimbSeen = Math.max(vMaxClimbSeen, st.speed);
            }
            vMaxAnySeen = Math.max(vMaxAnySeen, st.speed);
            // mean over an early window since a derivative's peak reads high
            if (level && tick > 10 && tick <= 60) {
                accelSum += filteredAccel;
                accelCount++;
            }
            if (tick == 60 && accelCount > 0) {
                accelSeen = accelSum / accelCount;
            }
            if (tick >= 160) {
                if (speedPass < 0) {
                    double measured = Math.max(Math.max(vMaxSeen, vMaxClimbSeen), vMaxAnySeen * 0.95);
                    if (measured > 5.0) {
                        gains.vMax = Math.max(10.0, measured);
                    }
                    gains.accelMax = FlightState.clamp(accelSeen, 0.2, 40.0);
                    gains.sanitize();
                    cmd.gainsChanged = true;
                    note(Lang.tr("tune.speed.prelim", Lang.num("%.1f", gains.vMax), Lang.num("%.2f", gains.accelMax)));
                    phase = PH_TRIM;
                    sub = 0;
                    tick = 0;
                    ptElev = 0;
                    ptSpeedSum = 0;
                    ptPitchSum = 0;
                    ptThrSum = 0;
                    ptCount = 0;
                    ptSteady = 0;
                    return;
                }
                sub = 1;
                tick = 0;
                sweepIdx = 0;
                sweepBest = -99.0;
                sweepBestPitch = Math.toRadians(12);
                sweepSum = 0;
                sweepCount = 0;
            }
            return;
        }
        if (sub == 1) {
            double test = Math.toRadians(CLIMB_SWEEP_DEG[
                    Math.min(sweepIdx, CLIMB_SWEEP_DEG.length - 1)]);
            cmd.pitchCmd = test;
            cmd.label = Lang.tr("tune.label.climb_sweep",
                    Lang.num("%+.0f", CLIMB_SWEEP_DEG[Math.min(sweepIdx, CLIMB_SWEEP_DEG.length - 1)]),
                    sweepIdx + 1, CLIMB_SWEEP_DEG.length);
            // wait for the speed to settle or the zoom out of the last attitude is measured
            boolean settledSpeed = Math.abs(filteredAccel) < 0.25;
            if (tick > CLIMB_STEP_SETTLE && (settledSpeed || tick > CLIMB_SETTLE_MAX) && level) {
                sweepSum += st.climbRate;
                sweepPitchSum += st.pitch;
                sweepCount++;
            }
            if (sweepCount >= CLIMB_STEP_MEASURE || tick >= CLIMB_SETTLE_MAX + CLIMB_STEP_MEASURE) {
                double mean = sweepCount > 0 ? sweepSum / sweepCount : -99.0;
                double achieved = sweepCount > 0 ? sweepPitchSum / sweepCount : test;
                // only a step with samples counts for the reached range or pitchWeak never fires
                if (sweepCount > 0) {
                    if (sweepAchCount == 0) {
                        sweepAchMin = achieved;
                        sweepAchMax = achieved;
                    } else {
                        sweepAchMin = Math.min(sweepAchMin, achieved);
                        sweepAchMax = Math.max(sweepAchMax, achieved);
                    }
                    sweepAchCount++;
                }
                if (mean > sweepBest) {
                    sweepBest = mean;
                    // reached not commanded since TECS takes its pitch ceiling from it
                    sweepBestPitch = achieved;
                }
                sweepIdx++;
                sweepSum = 0;
                sweepPitchSum = 0;
                sweepCount = 0;
                tick = 0;
                if (sweepIdx >= CLIMB_SWEEP_DEG.length) {
                    sub = 2;
                    double commanded = Math.toRadians(CLIMB_SWEEP_DEG[CLIMB_SWEEP_DEG.length - 1]
                            - CLIMB_SWEEP_DEG[0]);
                    double reached = sweepAchMax - sweepAchMin;
                    pitchWeak = sweepAchCount >= 3 && reached < commanded * 0.35;
                    if (pitchWeak) {
                        weakAxis[1] = true;
                        note(Lang.tr("tune.climb.no_authority", Lang.num("%+.0f", CLIMB_SWEEP_DEG[0]),
                                Lang.num("%+.0f", CLIMB_SWEEP_DEG[CLIMB_SWEEP_DEG.length - 1]),
                                Lang.num("%+.1f", Math.toDegrees(sweepAchMin)),
                                Lang.num("%+.1f", Math.toDegrees(sweepAchMax))));
                    } else {
                        note(Lang.tr("tune.climb.sweep", Lang.num("%+.0f", CLIMB_SWEEP_DEG[0]),
                                Lang.num("%+.0f", CLIMB_SWEEP_DEG[CLIMB_SWEEP_DEG.length - 1]),
                                Lang.num("%+.1f", Math.toDegrees(sweepAchMin)),
                                Lang.num("%+.1f", Math.toDegrees(sweepAchMax))));
                    }
                }
            }
            return;
        }
        cmd.pitchCmd = sweepBestPitch;
        cmd.label = Lang.tr("tune.label.climb_confirm", Lang.num("%+.0f", Math.toDegrees(sweepBestPitch)));
        if (tick > 24 && level) {
            sweepSum += st.climbRate;
            sweepCount++;
        }
        if (tick >= 24 + 40) {
            double confirmed = sweepCount > 0 ? sweepSum / sweepCount : sweepBest;
            boolean agrees = sweepBest > 0.2 && confirmed > sweepBest * 0.7;
            if (!agrees && climbRetries < 2) {
                climbRetries++;
                note(Lang.tr("tune.climb.not_confirmed", Lang.num("%.2f", confirmed), Lang.num("%.2f", sweepBest)));
                sub = 1;
                tick = 0;
                sweepIdx = 0;
                sweepBest = -99.0;
                sweepSum = 0;
                sweepCount = 0;
                sweepAchCount = 0;
                return;
            }
            double measuredVmax = Math.max(Math.max(vMaxSeen, vMaxClimbSeen), vMaxAnySeen * 0.95);
            double knownSpeed = Math.max(gains.identSpeed, gains.turnSpeed);
            if (knownSpeed > 3.0 && measuredVmax < knownSpeed * 0.7) {
                note(Lang.tr("tune.vmax.contradicts", Lang.num("%.1f", measuredVmax),
                        Lang.num("%.1f", knownSpeed), Lang.num("%.1f", gains.vMax)));
            } else {
                gains.vMax = Math.max(10.0, measuredVmax);
            }
            gains.climbMax = FlightState.clamp(Math.max(confirmed, 0.5), 2.0, 60.0);
            gains.climbPitch = sweepBestPitch;
            gains.accelMax = FlightState.clamp(accelSeen, 0.2, 40.0);
            gains.sanitize();
            cmd.gainsChanged = true;
            note(Lang.tr("tune.climb.result", Lang.num("%.2f", gains.climbMax),
                    Lang.num("%+.1f", Math.toDegrees(gains.climbPitch)),
                    gains.climbPitch < 0 ? Lang.tr("tune.climb.nose_down") : Component.empty(),
                    Lang.num("%.1f", gains.vMax)));
            climbRetries = 0;
            phase = PH_SPEED_GLIDE;
            sub = 0;
            tick = 0;
            glidePitch = gains.trimPitch - Math.toRadians(3.0);
            filteredHdot = st.climbRate;
            filteredAccel = 0;
            sinkSum = 0;
            sinkCount = 0;
            decelSeen = 0;
            sinkBest = 0;
            sinkBestPitch = gains.trimPitch - Math.toRadians(3.0);
            lastSpeedSample = Double.NaN;
        }
    }

    private void speedGlidePhase(TuneCmd cmd, FlightState st, FlightGains gains, double dt, int gyroMode) {
        cmd.label = Lang.tr("tune.label.stall");
        cmd.expectSlow = true;
        protExempt = true;
        if (guard(cmd, st)) {
            return;
        }
        if (sub == 0) {
            // climb first so the idle glide reaches the stall before the floor
            cmd.label = Lang.tr("tune.label.stall_climb");
            cmd.throttle = 1.0;
            cmd.rollCmd = 0.0;
            cmd.pitchCmd = gains.climbPitch;
            tick++;
            if (st.posY > holdAltRef + GLIDE_HEADROOM || tick > 900) {
                sub = 1;
                tick = 0;
            }
            return;
        }
        tick++;
        if (tick == 1) {
            filteredHdot = st.climbRate;
            // three degrees below the level attitude not below the horizon
            glidePitch = gains.trimPitch - Math.toRadians(3.0);
            sinkSum = 0;
            sinkCount = 0;
        }
        cmd.throttle = 0.08;
        cmd.rollCmd = 0.0;
        glidePitch += Math.toRadians(0.55) * dt;
        cmd.pitchCmd = Math.min(glidePitch, gains.trimPitch + Math.toRadians(14));
        filteredHdot += (st.climbRate - filteredHdot) * 0.12;
        boolean level = Math.abs(st.roll) < Math.toRadians(10);
        if (!Double.isNaN(lastSpeedSample)) {
            filteredAccel += ((st.speed - lastSpeedSample) / 0.05 - filteredAccel) * 0.2;
        }
        lastSpeedSample = st.speed;
        if (level && tick > 20 && tick <= 90) {
            decelSum += -filteredAccel;
            decelCount++;
        }
        if (tick == 90 && decelCount > 0) {
            decelSeen = decelSum / decelCount;
        }
        if (level && tick > 60 && st.climbRate < -0.5) {
            sinkSum += -st.climbRate;
            sinkCount++;
        }
        if (level) {
            // slowest speed it still flies at with the nose within 8 degrees of glidePitch
            if (tick > 60 && Math.abs(st.pitch - glidePitch) < Math.toRadians(8)) {
                vMinSeen = vMinSeen > 0 ? Math.min(vMinSeen, st.speed) : st.speed;
            }
            double sink = -st.climbRate;
            if (sink > sinkBest && st.speed < gains.vMax * 0.95) {
                sinkBest = sink;
                sinkBestPitch = st.pitch;
            }
        }
        // stall needs a sharp sink at low speed since a heavy glide sinks over 5 m/s
        boolean stallOnset = tick > 60 && filteredHdot < -7.0 && st.speed < gains.vMax * 0.55;
        boolean timeout = tick >= 320;
        // end above the floor since a floor touch re-flies the phase and can loop
        boolean lowAlt = st.posY < floorRef + 30.0;
        if (stallOnset || timeout || lowAlt) {
            double vMinNow = stallOnset ? Math.max(3.0, st.speed * 1.08)
                    : vMinSeen > 3.0 ? Math.max(3.0, vMinSeen * 1.15)
                    : Math.max(3.0, gains.vMax * 0.42);
            if (glideRun == 0 && glideRetries < 1) {
                glideVMin1 = vMinNow;
                glideSink1 = FlightState.clamp(sinkCount > 0 ? sinkSum / sinkCount : 5.0, 2.0, 30.0);
                glideRun = 1;
                glideRetries++;
                note(Lang.tr("tune.vmin.repeat", Lang.num("%.1f", vMinNow),
                        Lang.tr(stallOnset ? "tune.vmin.stall" : "tune.vmin.held")));
                restartPhase();
                return;
            }
            if (glideRun == 1) {
                boolean agrees = Math.abs(vMinNow - glideVMin1) < Math.max(1.0, glideVMin1 * 0.10);
                double chosen = agrees ? (vMinNow + glideVMin1) * 0.5 : Math.max(vMinNow, glideVMin1);
                note(Lang.tr("tune.vmin.pair", Lang.num("%.1f", glideVMin1), Lang.num("%.1f", vMinNow),
                        Lang.tr(agrees ? "tune.vmin.agree" : "tune.vmin.disagree"), Lang.num("%.1f", chosen)));
                vMinNow = chosen;
                sinkSum = (sinkCount > 0 ? sinkSum / sinkCount : 5.0) + glideSink1;
                sinkCount = 2;
            }
            gains.vMin = vMinNow;
            note(Lang.tr("tune.vmin.result", Lang.num("%.1f", gains.vMin),
                    stallOnset ? Lang.tr("tune.vmin.stall")
                            : vMinSeen > 3.0 ? Lang.tr("tune.vmin.held_at", Lang.num("%.1f", vMinSeen))
                            : Lang.tr("tune.vmin.fallback")));
            gains.sinkMax = FlightState.clamp(sinkCount > 0 ? sinkSum / sinkCount : 5.0, 2.0, 30.0);
            // a cruise placeholder until PH_TRIM and trimThrottle is left alone
            if (gains.cruise < gains.vMin * 1.1 || gains.cruise > gains.vMax) {
                gains.cruise = FlightState.clamp(gains.vMax * 0.72, gains.vMin * 1.3, gains.vMax * 0.95);
            }
            gains.decelIdle = FlightState.clamp(Math.max(decelSeen, 0.3), 0.2, 40.0);
            if (sinkBest > 0.5) {
                gains.sinkPitch = sinkBestPitch;
                gains.sinkPitchGyro = lastGyroPitch;
            }
            protExempt = false;
            gains.sanitize();
            cmd.gainsChanged = true;
            note(Lang.tr("tune.speeds", Lang.num("%.1f", gains.vMax), Lang.num("%.1f", gains.vMin),
                    Lang.num("%.1f", gains.cruise), Lang.num("%.2f", gains.climbMax), Lang.num("%.2f", gains.sinkMax),
                    Lang.num("%.2f", gains.trimThrottle),
                    lowAlt && !stallOnset ? Lang.tr("tune.speeds.cut_short") : Component.empty()));
            phase = PH_TRIM;
            sub = 0;
            tick = 0;
            ptElev = 0;
            ptSpeedSum = 0;
            ptPitchSum = 0;
            ptThrSum = 0;
            ptCount = 0;
            ptSteady = 0;
        }
    }

    // cruise and trim

    private double ptElev, ptSpeedSum, ptPitchSum, ptThrSum;
    private double ptHoldTrim;
    private int ptCount, ptSteady;
    private boolean cruiseMeasured;

    public boolean cruiseMeasured() {
        return cruiseMeasured;
    }
    private double ptThr, ptPitchTarget;

    private void trimPhase(TuneCmd cmd, FlightState st, FlightGains gains, double dt, int gyroMode) {
        cmd.label = Lang.tr("tune.label.trim");
        if (guard(cmd, st)) {
            ptSteady = 0;
            return;
        }
        tick++;
        if (!Double.isNaN(lastSpeedSample)) {
            filteredAccel += ((st.speed - lastSpeedSample) / 0.05 - filteredAccel) * 0.2;
        }
        lastSpeedSample = st.speed;
        if (tick == 1) {
            // start from what the cascade holds or from the level trim after a gate timeout
            ptHoldTrim = gateClean || levelTrimCount[1] < 20 ? cascadeSurf[1] : levelTrim[1];
            ptElev = ptHoldTrim * gains.pitchSign;
            ptThr = FlightState.clamp(lastThrottle > 0.05 ? lastThrottle : gains.trimThrottle, 0.2, 0.9);
            ptPitchTarget = FlightState.clamp(gains.trimPitch, Math.toRadians(-10), Math.toRadians(10));
        }

        cmd.rollCmd = 0.0;
        cmd.pitchCmd = ptPitchTarget;
        if (weakAxis[1]) {
            // a weak elevator is held where it flies level and the throttle finds level flight
            cmd.elevator = ptHoldTrim;
        } else {
            double hold = pitchHoldScale();
            double pitchErr = ptPitchTarget - st.pitch;
            ptElev = FlightState.clamp(ptElev + 0.6 * hold * pitchErr * dt, -1.0, 1.0);
            cmd.elevator = FlightState.clamp(
                    gains.pitchSign * (ptElev + hold * (1.2 * pitchErr - 0.3 * st.q)), -1.0, 1.0);
        }
        // slow on purpose or the throttle hunts around level
        double vsErr = -st.climbRate;
        ptThr = FlightState.clamp(ptThr + 0.012 * vsErr * dt, 0.05, 1.0);
        cmd.throttle = FlightState.clamp(ptThr + 0.015 * vsErr, 0.05, 1.0);
        if (tick % 40 == 0 && !weakAxis[1]) {
            if (ptThr > 0.92) {
                ptPitchTarget = Math.min(ptPitchTarget + Math.toRadians(1.0), Math.toRadians(10));
            } else if (ptThr < 0.12) {
                ptPitchTarget = Math.max(ptPitchTarget - Math.toRadians(1.0), Math.toRadians(-10));
            }
        }

        boolean steady = Math.abs(st.climbRate) < 0.5 && Math.abs(filteredAccel) < 0.12
                && Math.abs(st.roll) < Math.toRadians(8) && tick > 60;
        if (steady) {
            ptSteady++;
            ptSpeedSum += st.speed;
            ptPitchSum += st.pitch;
            ptThrSum += cmd.throttle;
            ptCount++;
        } else {
            // only one continuous stretch is averaged
            ptSteady = 0;
            ptSpeedSum = 0;
            ptPitchSum = 0;
            ptThrSum = 0;
            ptCount = 0;
        }
        // 100 ticks since a short level stretch can be a phugoid's top
        if (ptSteady >= 100 || tick > 1400) {
            if (ptCount >= 60) {
                double thr = ptThrSum / ptCount;
                gains.cruise = FlightState.clamp(ptSpeedSum / ptCount,
                        gains.vMin * 1.2, gains.vMax * 0.98);
                gains.trimThrottle = FlightState.clamp(thr, 0.1, 1.0);
                gains.trimPitch = FlightState.clamp(ptPitchSum / ptCount, -0.30, 0.30);
                gains.sanitize();
                cruiseMeasured = true;
                cmd.gainsChanged = true;
                note(Lang.tr("tune.trim.measured", Lang.num("%.1f", gains.cruise),
                        Lang.num("%.2f", gains.trimThrottle), Lang.num("%.1f", Math.toDegrees(gains.trimPitch)),
                        tick / 20, ptSteady >= 40 ? Component.empty() : Lang.tr("tune.trim.timeout")));
            } else {
                note(Lang.tr("tune.trim.not_found", tick / 20, Lang.num("%.2f", ptThr),
                        Lang.num("%.1f", st.climbRate), Lang.num("%.1f", gains.cruise)));
            }
            if (speedPass < 0 && !gyroSweepNeeded(gyroMode)) {
                phase = PH_ROLL_FF;
                sub = 0;
                tick = 0;
                twitchNo = 0;
                return;
            }
            // TECS works to a time constant so there is no height step to calibrate
            leaveAltStep(cmd, gains, gyroMode);
        }
    }

    // m above the datum the stall probe climbs to so it ends at the stall not the floor
    private static final double GLIDE_HEADROOM = 90.0;
    private static final double ALT_STEP_M = 35.0;
    private static final int ALT_STEP_TRIES = 6;
    private int asTry;
    private double asBase, asBestScore = Double.MAX_VALUE;
    private boolean asReached, asRising, asReachedUp, asReachedDown;
    private int asRiseTicks, asSteadyCount, asRiseUp, asRiseDown;
    private double asPeak, asSteadySum, asPeakUp, asPeakDown, asSteadyUp, asSteadyDown;
    private int asTrimCount;
    private final FlightGains asBest = new FlightGains();
    private final SwingMeter asSwing = new SwingMeter();
    private double asSwingUp, asSwingDown;
    private boolean asFollowsUp, asFollowsDown;
    private double asSwingBeforeCut = Double.NaN;
    private boolean asCutUseless;
    private boolean asShareReset;

    private void altStepPhase(TuneCmd cmd, FlightState st, FlightGains gains, int gyroMode) {
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        cmd.rollCmd = 0.0;
        if (sub == 0) {
            cmd.label = Lang.tr("tune.label.alt_settle");
            cmd.altDem = holdAltRef;
            if (tick == 1) {
                asBase = holdAltRef;
                asTrimCount = 0;
                gains.eNormClimb = gains.climbMax;
                if (!asShareReset) {
                    asShareReset = true;
                    asSwingBeforeCut = Double.NaN;
                    asCutUseless = false;
                    gains.tPitchFbR = 1.0;
                    cmd.gainsChanged = true;
                }
            }
            boolean settled = Math.abs(st.posY - asBase) < 2.0 && Math.abs(st.climbRate) < 0.7
                    && Math.abs(st.roll) < Math.toRadians(8);
            if (settled) {
                asTrimCount++;
            }
            if (asTrimCount >= 30 || tick > 600) {
                if (asTrimCount < 30) {
                    note(Lang.tr("tune.alt.not_settled", Lang.num("%.1f", st.posY - asBase),
                            Lang.num("%.1f", st.climbRate)));
                }
                sub = 1;
                tick = 0;
                startAltHalf(st, true);
            }
            return;
        }
        double target = asRising ? asBase + ALT_STEP_M : asBase;
        cmd.altDem = target;
        cmd.label = Lang.tr("tune.label.alt_step", Lang.tr(asRising ? "tune.dir.up" : "tune.dir.down"),
                asTry + 1, ALT_STEP_TRIES);
        double err = target - st.posY;
        if (!asReached) {
            asRiseTicks++;
            if (Math.abs(err) < 5.0) {
                asReached = true;
                tick = 0;
            }
        } else {
            asPeak = Math.max(asPeak, asRising ? st.posY - target : target - st.posY);
            if (tick > 60) {
                asSteadySum += Math.abs(err);
                asSteadyCount++;
                asSwing.add(tick, st);
            }
        }
        if (tick >= 400) {
            if (asRising) {
                asRiseUp = asRiseTicks;
                asReachedUp = asReached;
                asPeakUp = asPeak;
                asSteadyUp = asSteadyCount > 0 ? asSteadySum / asSteadyCount : 30.0;
                asSwingUp = asSwing.swing();
                asFollowsUp = asSwing.follows();
                sub = 2;
                tick = 0;
                startAltHalf(st, false);
                return;
            }
            asRiseDown = asRiseTicks;
            asReachedDown = asReached;
            asPeakDown = asPeak;
            asSteadyDown = asSteadyCount > 0 ? asSteadySum / asSteadyCount : 30.0;
            asSwingDown = asSwing.swing();
            asFollowsDown = asSwing.follows();
            scoreAltStep(cmd, gains, gyroMode);
        }
    }

    private void startAltHalf(FlightState st, boolean up) {
        asRising = up;
        asReached = false;
        asRiseTicks = 0;
        asPeak = 0;
        asSteadySum = 0;
        asSteadyCount = 0;
        asSwing.reset();
    }

    private void scoreAltStep(TuneCmd cmd, FlightGains gains, int gyroMode) {
        double idealUp = 20.0 * (ALT_STEP_M / Math.max(gains.climbMax, 1.0)) + 40.0;
        double idealDown = 20.0 * (ALT_STEP_M / Math.max(gains.sinkMax, 1.0)) + 40.0;
        double riseUp = asRiseUp / Math.max(idealUp, 20.0);
        double riseDown = asRiseDown / Math.max(idealDown, 20.0);
        double rise = Math.max(riseUp, riseDown);
        double overshoot = Math.max(asPeakUp, asPeakDown) / ALT_STEP_M;
        double steady = Math.max(asSteadyUp, asSteadyDown);
        double swing = Math.max(asSwingUp, asSwingDown);
        boolean swingOurs = asSwingUp >= asSwingDown ? asFollowsUp : asFollowsDown;
        double score = rise * 10.0 + overshoot * 40.0 + steady * 4.0
                + Math.max(0.0, Math.toDegrees(swing) - 0.8) * 15.0;
        note(Lang.tr("tune.alt.step", asTry + 1,
                Lang.num("%.2f", riseUp), asReachedUp ? Component.empty() : Lang.tr("tune.alt.not_reached"),
                Lang.num("%.2f", riseDown), asReachedDown ? Component.empty() : Lang.tr("tune.alt.not_reached"),
                Lang.num("%.0f", overshoot * 100.0), Lang.num("%.1f", steady), Lang.num("%.1f", score)));
        note(Lang.tr("tune.swing", Lang.num("%.1f", Math.toDegrees(swing)), Lang.num("%.2f", gains.tPitchFbR),
                swingOurs ? Component.empty() : Lang.tr("tune.swing.rate")));
        if (score < asBestScore) {
            asBestScore = score;
            CompoundTag tag = new CompoundTag();
            gains.save(tag);
            asBest.load(tag);
        }
        boolean swinging = swing > SWING_LIMIT && swingOurs;
        boolean arrived = asReachedUp && asReachedDown;
        boolean good = arrived && rise < 1.5 && overshoot < 0.12 && steady < 3.0 && !swinging;
        asTry++;
        int tries = speedPass < 0 ? 3 : ALT_STEP_TRIES;
        if (good || asTry >= tries) {
            CompoundTag tag = new CompoundTag();
            asBest.save(tag);
            gains.load(tag);
            gains.tPitchFbRRef = gains.tPitchFbR;
            cmd.gainsChanged = true;
            note(Lang.tr("tune.alt.accepted", Lang.num("%.2f", gains.tAltP), Lang.num("%.2f", gains.tPitchP),
                    Lang.num("%.3f", gains.tPitchI), Lang.num("%.2f", gains.tThrP), Lang.num("%.2f", gains.tThrI),
                    Lang.num("%.1f", Math.toDegrees(gains.trimPitch)), Lang.num("%.2f", gains.trimThrottle),
                    Lang.num("%.2f", gains.tPitchFbR),
                    good ? Component.empty() : Lang.tr("tune.airframe_limit")));
            asTry = 0;
            asBestScore = Double.MAX_VALUE;
            asSwingBeforeCut = Double.NaN;
            leaveAltStep(cmd, gains, gyroMode);
            return;
        }
        if (!Double.isNaN(asSwingBeforeCut)) {
            if (swing > asSwingBeforeCut * 0.75) {
                asCutUseless = true;
                gains.tPitchFbR = Math.min(1.0, gains.tPitchFbR / FB_CUT);
                note(Lang.tr("tune.swing.useless", Lang.num("%.2f", gains.tPitchFbR)));
            }
            asSwingBeforeCut = Double.NaN;
        }
        if (swinging && !asCutUseless && gains.tPitchFbR > FlightGains.PITCH_FB_MIN + 1.0E-6) {
            asSwingBeforeCut = swing;
            double before = gains.tPitchFbR;
            gains.tPitchFbR = Math.max(FlightGains.PITCH_FB_MIN, gains.tPitchFbR * FB_CUT);
            note(Lang.tr("tune.swing.cut", Lang.num("%.2f", before), Lang.num("%.2f", gains.tPitchFbR)));
            gains.sanitize();
            cmd.gainsChanged = true;
            restarts++;
            sub = 0;
            tick = 0;
            return;
        }
        double pitchK = pitchWeak ? 1.0 : 1.20;
        if (!arrived) {
            gains.tAltP *= 1.30;
            gains.tPitchP *= pitchK;
            gains.tThrP *= pitchWeak ? 1.30 : 1.15;
        } else if (overshoot > 0.25) {
            gains.tPitchP *= 0.82;
            gains.tAltP *= 0.88;
            gains.tPitchI *= 0.75;
            if (pitchWeak) {
                gains.tThrP *= 0.85;
            }
        } else if (rise > 1.6) {
            gains.tAltP *= 1.30;
            gains.tPitchP *= pitchK;
            gains.tThrP *= pitchWeak ? 1.30 : 1.15;
        } else if (steady > 3.0) {
            gains.tPitchI *= 1.45;
            gains.tThrI *= 1.20;
        } else if (pitchWeak) {
            gains.tThrP *= 1.10;
        } else {
            gains.tPitchP *= 1.10;
        }
        gains.sanitize();
        cmd.gainsChanged = true;
        restarts++;
        sub = 0;
        tick = 0;
    }

    private void leaveAltStep(TuneCmd cmd, FlightGains gains, int gyroMode) {
        sub = 0;
        tick = 0;
        if (speedPass < 0) {
            phase = gyroMode == 2 ? PH_GYRO_ROLL
                    : pitchDynamicMode(gyroMode) ? PH_GYRO_PITCH : PH_ROLL_FF;
            startGyroSweep();
            return;
        }
        phase = PH_TURN;
        turnRateSum = 0;
        turnSinkSum = 0;
        turnSpeedSum = 0;
        turnSamples = 0;
        turnRollSum = 0;
        turnRollCount = 0;
        turnRadiusOk = Double.NaN;
    }

    // bank hold and turn
    private static final int BANK_TRIES = 6;
    private int bcTry, bcCount;
    private double bcErrSum, bcWorst, bcThrSum, bcBestScore = Double.MAX_VALUE;
    private double bcBestThr, bcBestSpd;
    private final SwingMeter bcSwing = new SwingMeter();
    private double bcSwingBeforeCut = Double.NaN;
    private boolean bcCutUseless;

    private void bankCompPhase(TuneCmd cmd, FlightState st, FlightGains gains) {
        if (guard(cmd, st)) {
            return;
        }
        tick++;
        cmd.altDem = holdAltRef;
        cmd.freeBank = true;
        if (sub == 0) {
            cmd.label = Lang.tr("tune.label.bank_settle");
            cmd.rollCmd = 0.0;
            if ((tick > 40 && Math.abs(st.posY - holdAltRef) < 3.0 && Math.abs(st.roll) < 0.15)
                    || tick > 240) {
                sub = 1;
                tick = 0;
                bcErrSum = 0;
                bcCount = 0;
                bcWorst = 0;
                bcThrSum = 0;
                bcSwing.reset();
            }
            return;
        }
        cmd.rollCmd = turnTestBank;
        cmd.label = Lang.tr("tune.label.bank_hold", bcTry + 1, BANK_TRIES);
        boolean established = tick > 40 && Math.abs(st.roll - turnTestBank) < Math.toRadians(8);
        if (established) {
            double err = st.posY - holdAltRef;               // negative is sagging
            bcErrSum += err;
            bcWorst = Math.min(bcWorst, err);
            bcThrSum += lastThrottle;
            bcCount++;
            bcSwing.add(tick, st);
        }
        if (tick >= 340) {
            scoreBankComp(cmd, gains);
        }
    }

    private void scoreBankComp(TuneCmd cmd, FlightGains gains) {
        if (bcCount < 20) {
            note(Lang.tr("tune.bank.not_established", bcTry + 1));
            bcTry++;
            if (bcTry >= BANK_TRIES) {
                gains.tBankThr = bcBestThr;
                gains.tBankSpd = bcBestSpd;
                // identification ends here too however badly this went
                gains.tunedRates = true;
                gains.tunedSpeed = true;
                gains.sanitize();
                cmd.gainsChanged = true;
                bcTry = 0;
                bcBestScore = Double.MAX_VALUE;
                phase = PH_DONE;
            }
            sub = 0;
            tick = 0;
            return;
        }
        double mean = bcErrSum / bcCount;
        double score = Math.abs(mean) * 2.0 + Math.abs(bcWorst);
        double meanThr = bcCount > 0 ? bcThrSum / bcCount : 0.0;
        note(Lang.tr("tune.bank.try", bcTry + 1, Lang.num("%.1f", mean), Lang.num("%.1f", bcWorst),
                Lang.num("%.2f", meanThr), Lang.num("%.1f", score)));
        double swing = bcSwing.swing();
        boolean swingOurs = bcSwing.follows();
        note(Lang.tr("tune.swing", Lang.num("%.1f", Math.toDegrees(swing)), Lang.num("%.2f", gains.tPitchFbR),
                swingOurs ? Component.empty() : Lang.tr("tune.swing.rate")));
        if (score < bcBestScore) {
            bcBestScore = score;
            bcBestThr = gains.tBankThr;
            bcBestSpd = gains.tBankSpd;
        }
        boolean swinging = swing > SWING_LIMIT && swingOurs;
        boolean good = Math.abs(mean) < 3.0 && bcWorst > -6.0 && !swinging;
        bcTry++;
        if (!Double.isNaN(bcSwingBeforeCut)) {
            if (swing > bcSwingBeforeCut * 0.75) {
                bcCutUseless = true;
                gains.tPitchFbR = Math.min(1.0, gains.tPitchFbR / FB_CUT);
                note(Lang.tr("tune.swing.useless", Lang.num("%.2f", gains.tPitchFbR)));
            }
            bcSwingBeforeCut = Double.NaN;
        }
        if (!good && bcTry < BANK_TRIES && swinging && !bcCutUseless
                && gains.tPitchFbR > FlightGains.PITCH_FB_MIN + 1.0E-6) {
            bcSwingBeforeCut = swing;
            double before = gains.tPitchFbR;
            gains.tPitchFbR = Math.max(FlightGains.PITCH_FB_MIN, gains.tPitchFbR * FB_CUT);
            note(Lang.tr("tune.swing.cut", Lang.num("%.2f", before), Lang.num("%.2f", gains.tPitchFbR)));
            gains.sanitize();
            cmd.gainsChanged = true;
            sub = 0;
            tick = 0;
            return;
        }
        if (good || bcTry >= BANK_TRIES) {
            gains.tBankThr = bcBestThr;
            gains.tBankSpd = bcBestSpd;
            gains.tPitchFbRRef = gains.tPitchFbR;
            gains.sanitize();
            cmd.gainsChanged = true;
            note(Lang.tr("tune.bank.accepted", Lang.num("%.2f", gains.tBankThr), Lang.num("%.2f", gains.tBankSpd),
                    good ? Component.empty() : Lang.tr("tune.airframe_limit")));
            // identification is complete only here so an aborted session is never marked tuned
            gains.tunedRates = true;
            gains.tunedSpeed = true;
            bcTry = 0;
            bcBestScore = Double.MAX_VALUE;
            bcSwingBeforeCut = Double.NaN;
            phase = PH_DONE;
            sub = 0;
            tick = 0;
            return;
        }
        if (mean < -3.0) {
            if (meanThr > 0.95) {
                gains.tBankSpd *= 1.30;
            } else {
                gains.tBankThr *= 1.35;
            }
        } else if (mean > 3.0) {
            gains.tBankThr *= 0.78;
        } else {
            gains.tBankThr *= 1.08;
        }
        gains.sanitize();
        cmd.gainsChanged = true;
        restarts++;        // the core clears its integrators so one try's sag does not flatter the next
        sub = 0;
        tick = 0;
    }

    private void turnPhase(TuneCmd cmd, FlightState st, FlightGains gains, double dt, int gyroMode) {
        // the second run turns the other way to catch an asymmetric airframe
        double bank = sub == 0 ? turnTestBank : -turnTestBank;
        cmd.label = Lang.tr("tune.label.turn", Lang.tr(sub == 0 ? "tune.dir.right" : "tune.dir.left"));
        if (guard(cmd, st)) {
            turnHold = 0;
            return;
        }
        tick++;
        if (!turnOnPower) {
            cmd.throttle = gains.trimThrottle;   // fixed thrust so bankSink is measurable
        }
        cmd.rollCmd = bank;
        if (tick > 40) {
            turnRollSum += Math.abs(st.roll);
            turnRollCount++;
        }
        cmd.freeBank = true;
        double bankErr = Math.abs(st.roll - bank);
        if (bankErr < Math.toRadians(8) && st.groundSpeed > 3.0 && st.snapFresh) {
            // 2 s of established bank first since the roll-in has not spun up the yaw rate
            turnHold++;
            double rate = Math.abs(st.yawRateWorld);
            if (turnHold > 40 && rate < Math.toRadians(60)) {
                turnRateSum += rate;
                turnSinkSum += Math.max(0.0, -st.climbRate);
                turnSpeedSum += st.groundSpeed;
                turnSamples++;
            }
        } else {
            turnHold = 0;
        }
        if (tick >= 300 || turnSamples >= 100) {
            double omega = turnSamples >= 30 ? turnRateSum / turnSamples : 0.0;
            double speed = turnSamples >= 30 ? turnSpeedSum / turnSamples : 0.0;
            double radius = omega > 0.02 && speed > 3.0
                    ? FlightState.clamp(speed / omega, 5.0, 3000.0) : Double.NaN;
            double sink = turnSamples >= 30 ? FlightState.clamp(turnSinkSum / turnSamples, 0.0, 30.0)
                    : Double.NaN;
            double meanRollDeg = turnRollCount > 0 ? Math.toDegrees(turnRollSum / turnRollCount) : 0.0;
            String dir = sub == 0 ? "right" : "left";
            if (!Double.isNaN(radius)) {
                turnRadiusOk = radius;
                turnSpeedOk = speed;
                turnSinkOk = sink;
            }
            if (sub == 0 && !Double.isNaN(radius)) {
                turnRadius1 = radius;
                turnSpeed1 = speed;
                turnSink1 = sink;
                sub = 1;
                tick = 0;
                turnHold = 0;
                turnRateSum = 0;
                turnSinkSum = 0;
                turnSpeedSum = 0;
                turnSamples = 0;
                turnRollSum = 0;
                turnRollCount = 0;
                return;
            }
            if (sub == 1 && !Double.isNaN(radius) && !Double.isNaN(turnRadius1)) {
                boolean agrees = Math.abs(radius - turnRadius1)
                        < Math.max(12.0, turnRadius1 * 0.25);
                if (!agrees && turnRetries < 2) {
                    note(Lang.tr("tune.turn.not_repeated", Lang.num("%.0f", radius), Lang.num("%.0f", turnRadius1)));
                    // clear turnRadius1 first since restartPhase() reads it
                    turnRetries++;
                    turnRadius1 = Double.NaN;
                    restartPhase();
                    return;
                }
                radius = (radius + turnRadius1) * 0.5;
                speed = (speed + turnSpeed1) * 0.5;
                sink = (sink + turnSink1) * 0.5;
            }
            double allowed = turnRoomCount > 0 ? turnRoomSum / turnRoomCount - Math.toRadians(1.0) : Double.NaN;
            turnRoomSum = 0;
            turnRoomCount = 0;
            if (Double.isNaN(radius) && allowed < turnTestBank - Math.toRadians(4.0) && turnTestBank > Math.toRadians(10.5)) {
                // the limits kept the bank so fly both sides again at what they allow
                turnTestBank = FlightState.clamp(Math.max(allowed, Math.toRadians(meanRollDeg)), Math.toRadians(10), TURN_TEST_BANK_FULL);
                note(Lang.tr("tune.turn.limited", Lang.num("%.0f", Math.toDegrees(turnTestBank))));
                turnRadius1 = Double.NaN;
                restartPhase();
                return;
            }
            if (Double.isNaN(radius) && turnRetries < 2) {
                note(Lang.tr("tune.turn.not_established", Lang.tr("tune.dir." + dir), Lang.num("%.0f", meanRollDeg),
                        Lang.num("%.0f", Math.toDegrees(turnTestBank)), turnSamples));
                turnRetries++;
                turnRadius1 = Double.NaN;
                restartPhase();
                return;
            }
            if (Double.isNaN(radius)) {
                note(Lang.tr("tune.turn.impossible", Lang.tr("tune.dir." + dir + ".upper"),
                        Lang.num("%.0f", meanRollDeg), Lang.num("%.0f", Math.toDegrees(turnTestBank))));
                airframeFault = Lang.tr("tune.fault.turn", Lang.tr("tune.dir." + dir));
                airframeFaultAxis = -1;
                turnDirOk = sub == 0 ? -1 : 1;
                note(Lang.tr("tune.turn.one_side", Lang.tr(turnDirOk > 0 ? "tune.dir.right" : "tune.dir.left")));
                if (!Double.isNaN(turnRadiusOk)) {
                    radius = turnRadiusOk;
                    speed = turnSpeedOk;
                    sink = turnSinkOk;
                    note(Lang.tr("tune.turn.keep_working_side", Lang.num("%.0f", radius), Lang.num("%.1f", speed)));
                }
            }
            if (!Double.isNaN(radius)) {
                gains.turnRadius = radius;
                gains.turnSpeed = speed;
                gains.turnBank = turnTestBank;
                gains.bankSink = sink;
                gains.sanitize();
                cmd.gainsChanged = true;
                note(Lang.tr("tune.turn.result", Lang.num("%.0f", Math.toDegrees(turnTestBank)),
                        Lang.num("%.0f", gains.turnRadius), Lang.num("%.1f", gains.turnSpeed),
                        Lang.num("%.2f", gains.bankSink)));
            }
            turnRetries = 0;
            turnRadius1 = Double.NaN;
            phase = PH_BANK_COMP;
            sub = 0;
            tick = 0;
            bcTry = 0;
            bcBestScore = Double.MAX_VALUE;
            bcBestThr = gains.tBankThr;
            bcBestSpd = gains.tBankSpd;
        }
    }

    // gyro assist sweep

    private void startGyroSweep() {
        gGuardHit = false;
        gyroLevelIdx = 0;
        gyroBestLevel = provisional(phase == PH_GYRO_PITCH);
        gyroBestScore = Double.MAX_VALUE;
        gyroWorseRun = 0;
        gyroTicksTotal = 0;
        sub = 0;
        startGyroLevel();
    }

    // Leaves gGuardHit set so a level that departed is still booked as failed
    private void startGyroLevel() {
        gyroSeg = 0;
        tick = 0;
        gyroPeakReached = 0;
        gyroFlips = 0;
        gyroLastRate = 0;
        gyroPeakSinceCross = 0;
        gHoldErrSum = 0;
        gHoldCount = 0;
        gRecoverTicks = 0;
        gRecovered = false;
        gOvershoot = 0;
    }

    private void gyroPhase(TuneCmd cmd, FlightState st, FlightGains gains, int axis, int gyroMode) {
        boolean pitchAxis = axis == 1;
        int testLevel = GYRO_SWEEP_LEVELS[Math.min(gyroLevelIdx, GYRO_SWEEP_LEVELS.length - 1)];
        cmd.label = Lang.tr("tune.label.gyro", axisName(pitchAxis ? 1 : 0), testLevel, gyroLevelIdx + 1,
                GYRO_SWEEP_LEVELS.length);
        if (pitchAxis) {
            cmd.gyroPitch = testLevel;
            // mode 3 is dynamic pitch over the player's static roll so roll is left to the core
            cmd.gyroRoll = gyroMode == 3 ? -1
                    : tunedGyroRoll > 0 ? tunedGyroRoll : provisional(false);
        } else {
            cmd.gyroRoll = testLevel;
            cmd.gyroPitch = pitchDynamicMode(gyroMode) ? provisional(true) : -1;
        }
        if (guard(cmd, st)) {
            // only a departure after the level started flying fails it
            if (guardAttitude && (tick > 0 || gyroSeg > 0)) {
                gGuardHit = true;
            }
            return;
        }
        if (gGuardHit) {
            nextGyroLevel(cmd, gains, axis, gyroMode, testLevel, 1000.0);
            return;
        }
        gyroTicksTotal++;
        if (gyroTicksTotal > 2600) {
            finishGyroAxis(cmd, gains, axis, gyroMode);
            return;
        }
        tick++;

        double angle = pitchAxis ? st.pitch : st.roll;
        double target = pitchAxis ? Math.toRadians(10) : Math.toRadians(25);
        cmd.rollCmd = 0.0;
        // pitch holds altitude through TECS except in the step and the release
        cmd.pitchCmd = pitchAxis && gyroSeg == 3 ? 0.0 : Double.NaN;
        cmd.altDem = holdAltRef;

        switch (gyroSeg) {
            case 0 -> {
                if (tick >= GYRO_SETTLE) {
                    gyroSeg = 1;
                    tick = 0;
                }
            }
            case 1 -> {
                if (tick == 1) {
                    // height at the start of this hold so a level is not charged for the last one
                    gHoldAlt = st.posY;
                }
                // pitch scored on height error at 0.5 deg per m since zero pitch is the gyro's own aim
                gHoldErrSum += pitchAxis
                        ? Math.toRadians(Math.abs(st.posY - gHoldAlt) * 0.5)
                        : Math.abs(angle);
                gHoldCount++;
                countGyroRing(axisRate(st, axis));
                if (tick >= GYRO_HOLD) {
                    gyroSeg = 2;
                    tick = 0;
                    gyroPeakReached = 0;
                }
            }
            case 2 -> {
                if (pitchAxis) {
                    cmd.pitchCmd = target;
                } else {
                    cmd.rollCmd = target;
                }
                gyroPeakReached = Math.max(gyroPeakReached, angle);
                countGyroRing(axisRate(st, axis));
                if (tick >= GYRO_STEP) {
                    gyroSeg = 3;
                    tick = 0;
                }
            }
            default -> {
                if (!gRecovered) {
                    gRecoverTicks++;
                    if (Math.abs(angle) < Math.toRadians(5)) {
                        gRecovered = true;
                    }
                } else {
                    gOvershoot = Math.max(gOvershoot, -angle);  // swing through to the other side
                }
                countGyroRing(axisRate(st, axis));
                if (tick >= GYRO_BACK) {
                    nextGyroLevel(cmd, gains, axis, gyroMode, testLevel, scoreGyroLevel(target));
                }
            }
        }
    }

    private static boolean pitchDynamicMode(int gyroMode) {
        return gyroMode == 2 || gyroMode == 3;
    }

    private void countGyroRing(double rate) {
        gyroPeakSinceCross = Math.max(gyroPeakSinceCross, Math.abs(rate));
        if (Math.signum(rate) != Math.signum(gyroLastRate) && rate != 0.0) {
            if (gyroPeakSinceCross > Math.toRadians(20)) {
                gyroFlips++;
            }
            gyroPeakSinceCross = 0;
        }
        gyroLastRate = rate;
    }

    // lower is better
    private double scoreGyroLevel(double target) {
        double holdErrDeg = gHoldCount > 0 ? Math.toDegrees(gHoldErrSum / gHoldCount) : 90.0;
        double authority = gyroPeakReached / Math.max(target, 1.0E-6);
        int recover = gRecovered ? gRecoverTicks : GYRO_BACK * 2;
        return holdErrDeg * 1.5
                + gyroFlips * 4.0
                + recover * 0.20
                + Math.toDegrees(Math.max(0.0, gOvershoot)) * 0.5
                + Math.max(0.0, 0.75 - authority) * 80.0;
    }

    private void nextGyroLevel(TuneCmd cmd, FlightGains gains, int axis, int gyroMode,
                               int testLevel, double score) {
        note(Lang.tr("tune.gyro.level", axisName(axis), testLevel, Lang.num("%.1f", score)));
        if (score < gyroBestScore - GYRO_MARGIN) {
            gyroBestScore = score;
            gyroBestLevel = testLevel;
            gyroWorseRun = 0;
        } else if (score > gyroBestScore * 1.8 + 15.0) {
            gyroWorseRun++;
        } else {
            gyroWorseRun = 0;              // two in a row must really be in a row
        }
        gGuardHit = false;
        gyroLevelIdx++;
        if (gyroLevelIdx >= GYRO_SWEEP_LEVELS.length
                || (gyroWorseRun >= 2 && gyroBestScore < Double.MAX_VALUE)) {
            finishGyroAxis(cmd, gains, axis, gyroMode);
            return;
        }
        startGyroLevel();
    }

    private void finishGyroAxis(TuneCmd cmd, FlightGains gains, int axis, int gyroMode) {
        if (gyroBestScore >= Double.MAX_VALUE) {
            gyroBestLevel = provisional(axis == 1);
        }
        note(Lang.tr("tune.gyro.accepted", axisName(axis), gyroBestLevel,
                Lang.num("%.1f", gyroBestScore >= Double.MAX_VALUE ? -1.0 : gyroBestScore)));
        if (axis == 0) {
            gains.gyroRollAuto = gyroBestLevel;
            tunedGyroRoll = gyroBestLevel;
            cmd.gainsChanged = true;
            phase = gyroMode == 2 || gyroMode == 3 ? PH_GYRO_PITCH : PH_ROLL_FF;
        } else {
            gains.gyroPitchAuto = gyroBestLevel;
            tunedGyroPitch = gyroBestLevel;
            cmd.gainsChanged = true;
            phase = PH_ROLL_FF;
        }
        sub = 0;
        tick = 0;
        twitchNo = 0;
        gains.sanitize();
        startGyroSweep();
    }

    // Returns true while it still waits for clean level flight
    private boolean stabilizeGate(TuneCmd cmd, FlightState st, FlightGains gains) {
        stabilizeTotal++;
        // the glide settles at its headroom height not down on the datum
        double target = phase == PH_SPEED_GLIDE ? holdAltRef + GLIDE_HEADROOM : holdAltRef;
        double err = target - st.posY;
        cmd.rollCmd = 0.0;
        // demand kept 45 m below or 30 m above the craft so the return is brisk but bounded
        cmd.altDem = st.posY + FlightState.clamp(err, -45.0, 30.0);
        boolean onDatum = Math.abs(err) < 15.0;
        boolean clean = onDatum
                && Math.abs(st.roll) < Math.toRadians(7)
                && Math.abs(st.pitch) < Math.toRadians(12)
                && Math.abs(st.p) < Math.toRadians(10)
                && Math.abs(st.q) < Math.toRadians(10)
                && Math.abs(st.r) < Math.toRadians(10)
                && Math.abs(st.climbRate) < 1.5
                && st.speed > gains.vMin * 1.1;
        stableTicks = clean ? stableTicks + 1 : 0;
        int cap = STABILIZE_CAP * (stabilizeExtended ? 2 : 1);
        gateClean = stableTicks >= 20;
        if (stableTicks >= 20 || stabilizeTotal > cap) {
            if (stabilizeTotal > cap) {
                if (!stabilizeExtended && Math.abs(err) > 20.0) {
                    stabilizeExtended = true;
                    note(Lang.tr("tune.settle.extend", Lang.num("%.0f", err)));
                    return true;
                }
                note(Lang.tr("tune.settle.timeout", Lang.num("%.0f", cap / 20.0), Lang.num("%.0f", err)));
            }
            stabilizeExtended = false;
            needStabilize = false;
            return false;
        }
        cmd.label = Lang.tr("tune.label.settle_before", Lang.num("%+.0f", err));
        return true;
    }

    // ticks enough to fly back the climb sweep's hundred metres
    private static final int STABILIZE_CAP = 900;
    private boolean stabilizeExtended;
    private boolean gateClean;

    // Returns true while the experiment is paused for a recovery
    private boolean guard(TuneCmd cmd, FlightState st) {
        if (sub == 3) {
            tick++;
            cmd.label = Lang.tr("tune.label.settle");
            boolean attitude = Math.abs(st.roll) < Math.toRadians(15)
                    && Math.abs(st.pitch) < Math.toRadians(20);
            // and above the floor or the core is still climbing it out
            boolean clear = st.posY > floorRef + 8.0;
            if ((tick >= 30 && attitude && clear) || tick > 400) {
                if (restartPending) {
                    restartPhase();
                    restartPending = false;
                } else {
                    sub = 0;
                    tick = 0;
                }
            }
            return true;
        }
        boolean attitude = Math.abs(st.roll) > Math.toRadians(55)
                || Math.abs(st.pitch) > Math.toRadians(35);
        if (attitude || st.posY < floorRef || st.posY < holdAltRef - 120.0) {
            sub = 3;
            tick = 0;
            restartPending = !restartsExhausted;
            guardAttitude = attitude;
            return true;
        }
        return false;
    }

    private static double axisRate(FlightState st, int axis) {
        return axis == 0 ? st.p : axis == 1 ? st.q : st.r;
    }

    private static void setAxisOverride(TuneCmd cmd, int axis, double value) {
        switch (axis) {
            case 0 -> cmd.aileron = value;
            case 1 -> cmd.elevator = value;
            default -> cmd.rudder = value;
        }
    }
}
