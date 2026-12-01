package com.createardunautics.autopilot.flight;

import net.minecraft.nbt.CompoundTag;

/**
 * Everything the autopilot learns about the airframe with angles in rad and speeds in m/s
 */
public final class FlightGains {

    public double rollFf = 0.60, rollP = 0.30, rollI = 0.30, rollD = 0.008, rollSign = 1.0;
    public double pitchFf = 1.00, pitchP = 0.45, pitchI = 0.45, pitchD = 0.012, pitchSign = 1.0;
    public double yawFf = 0.20, yawP = 0.15, yawI = 0.05, yawD = 0.0, yawSign = 1.0;

    public double vMin = 8.0;
    public double vMax = 30.0;
    public double cruise = 18.0;

    public double climbMax = 6.0;
    public double sinkMax = 5.0;

    public double trimThrottle = 0.55;
    public double trimPitch = DEFAULT_TRIM_PITCH;
    // trimPitch still at this means nothing has measured it
    public static final double DEFAULT_TRIM_PITCH = 0.02;

    // best climb and steepest usable descent attitudes measured so either may be nose-down
    public double climbPitch = 0.20;
    public double sinkPitch = -0.10;
    public double sinkPitchGyro = -1.0;

    // energy loop gains of which the flight laws use only tBankThr and tBankSpd
    public double tAltP = 0.35;
    public double tSpdP = 0.45;
    public double tThrFf = 0.55;
    public double tThrP = 0.35;
    public double tThrI = 0.40;
    public double tBalW = 0.60;
    public double tPitchP = 1.10;
    public double tPitchI = 0.06;
    public double tPitchFbR = 1.0;
    public double tPitchFbRRef;
    public double tBankThr = 0.55;       // scale on the throttle a bank costs where 0.55 is the plain rule
    public double tBankSpd = 0.50;
    public double eNormClimb;
    public double identSpeed = DEFAULT_IDENT_SPEED;
    public static final double DEFAULT_IDENT_SPEED = 20.0, DEFAULT_IDENT_PRESS = 0.6;
    public double rollFfRef, pitchFfRef, yawFfRef;

    // attitude P in rad/s per rad with ceilings set by the three tick dead time
    public static final double ATT_P_ROLL_MAX = 1.8;
    public static final double ATT_P_PITCH_MAX = 1.6;
    public double attPRoll = 1.4;
    public double attPPitch = 1.2;
    public double tTime = 5.0;
    public double alphaMax = Math.toRadians(18.0);
    public double identPress = DEFAULT_IDENT_PRESS;
    // AxisIdent power B signed by linkage and damping A per axis
    public double rollIdB, rollIdA, pitchIdB, pitchIdA, yawIdB, yawIdA;
    // bits 0 roll 1 pitch 2 yaw for axes the ground check found
    public int idGeom;
    // pitch moment per rad of incidence negative when stable
    public double pitchIdM;
    // incidence held with the elevator at neutral
    public double aoaZero = Double.NaN;
    public double envPress;
    // vMax came from the nose-down elevator stop not thrust so it moves with pressure
    public boolean vMaxAuth;
    public double liftC0, liftC1;
    public double liftC2;
    public double thrustAcc;
    public double standHeight = Double.NaN;
    // rudder roll over yaw
    public double rudRoll = Double.NaN;
    // share of a turn's side pull the rudder takes off under the lift fix
    public double rudSide = Double.NaN;
    public int lawKind;
    // TrimIdent's fit with layout +1 tail -1 foreplane
    public double trimA = Double.NaN, trimB = Double.NaN, trimLayout = 1.0;

    // a fifth more lift is a fifth more speed under Sable's law and a tenth under the lift fix
    public double cruiseFloor() {
        double span = vMin > 0.1 ? vMax / vMin - 1.0 : 1.0;
        double most = lawKind == 1 ? 0.095 : 0.2;
        double least = lawKind == 1 ? 0.04 : 0.08;
        return vMin * (1.0 + Math.max(least, Math.min(most, 0.5 * span)));
    }
    // nose up positive share of travel
    public double elevTrim;

    public double turnRadius;
    public double turnSpeed;
    public double turnBank;
    public double bankSink;
    public double accelMax = 1.2;
    public double decelIdle = 1.2;

    // weakest gyro hold redstone level per axis and 15 is off
    public double gyroRollAuto = 15.0;
    public double gyroPitchAuto = 15.0;

    // surface travel in degrees
    public double deflRoll = 30.0;
    public double deflPitch = 25.0;
    public double deflYaw = 20.0;

    public boolean tunedRates;
    public boolean tunedSpeed;
    public boolean pressReal;
    public boolean cruiseSeen;

    public void save(CompoundTag tag) {
        tag.putDouble("rFf", rollFf); tag.putDouble("rP", rollP); tag.putDouble("rI", rollI);
        tag.putDouble("rD", rollD); tag.putDouble("rS", rollSign);
        tag.putDouble("pFf", pitchFf); tag.putDouble("pP", pitchP); tag.putDouble("pI", pitchI);
        tag.putDouble("pD", pitchD); tag.putDouble("pS", pitchSign);
        tag.putDouble("yFf", yawFf); tag.putDouble("yP", yawP); tag.putDouble("yI", yawI);
        tag.putDouble("yD", yawD); tag.putDouble("yS", yawSign);
        tag.putDouble("vMin", vMin); tag.putDouble("vMax", vMax); tag.putDouble("cruise", cruise);
        tag.putDouble("climbMax", climbMax); tag.putDouble("sinkMax", sinkMax);
        tag.putDouble("trimThr", trimThrottle); tag.putDouble("trimPitch", trimPitch);
        tag.putDouble("climbPitch", climbPitch); tag.putDouble("sinkPitch", sinkPitch);
        tag.putDouble("sinkPitchGyro", sinkPitchGyro);
        tag.putDouble("tAltP", tAltP); tag.putDouble("tSpdP", tSpdP);
        tag.putDouble("tThrFf", tThrFf); tag.putDouble("tThrP", tThrP);
        tag.putDouble("tThrI", tThrI); tag.putDouble("tBalW", tBalW);
        tag.putDouble("tPitchP", tPitchP); tag.putDouble("tPitchI", tPitchI);
        tag.putDouble("tPitchFbR", tPitchFbR); tag.putDouble("tPitchFbRRef", tPitchFbRRef);
        tag.putDouble("tBankThr", tBankThr); tag.putDouble("tBankSpd", tBankSpd);
        tag.putDouble("eNormClimb", eNormClimb); tag.putDouble("identV", identSpeed);
        tag.putDouble("rFfRef", rollFfRef); tag.putDouble("pFfRef", pitchFfRef);
        tag.putDouble("yFfRef", yawFfRef);
        tag.putDouble("attPR", attPRoll); tag.putDouble("attPP", attPPitch);
        tag.putDouble("tTime", tTime); tag.putDouble("alphaMax", alphaMax);
        tag.putDouble("identP", identPress);
        tag.putDouble("rIdB", rollIdB); tag.putDouble("rIdA", rollIdA);
        tag.putDouble("pIdB", pitchIdB); tag.putDouble("pIdA", pitchIdA);
        tag.putDouble("pIdM", pitchIdM);
        if (Double.isFinite(aoaZero)) {
            tag.putDouble("aoaZero", aoaZero);
        }
        tag.putDouble("envP", envPress);
        tag.putBoolean("vMaxAuth", vMaxAuth);
        tag.putDouble("yIdB", yawIdB); tag.putDouble("yIdA", yawIdA);
        tag.putInt("idGeom", idGeom);
        tag.putDouble("liftC0", liftC0); tag.putDouble("liftC1", liftC1); tag.putDouble("liftC2", liftC2);
        tag.putDouble("thrustAcc", thrustAcc);
        if (Double.isFinite(rudRoll)) {
            tag.putDouble("rudRoll", rudRoll);
        }
        if (Double.isFinite(rudSide)) {
            tag.putDouble("rudSide", rudSide);
        }
        if (Double.isFinite(standHeight)) {
            tag.putDouble("standH", standHeight);
        }
        tag.putInt("lawKind", lawKind);
        if (Double.isFinite(trimA) && Double.isFinite(trimB)) {
            tag.putDouble("trimA", trimA);
            tag.putDouble("trimB", trimB);
            tag.putDouble("trimL", trimLayout);
        }
        tag.putDouble("elevTrim", elevTrim);
        tag.putDouble("turnR", turnRadius); tag.putDouble("turnV", turnSpeed);
        tag.putDouble("turnB", turnBank);
        tag.putDouble("bankSink", bankSink);
        tag.putDouble("accMax", accelMax); tag.putDouble("decIdle", decelIdle);
        tag.putDouble("gyroR", gyroRollAuto); tag.putDouble("gyroP", gyroPitchAuto);
        tag.putDouble("deflR", deflRoll); tag.putDouble("deflP", deflPitch);
        tag.putDouble("deflY", deflYaw);
        tag.putBoolean("pressReal", pressReal);
        tag.putBoolean("tunedRates", tunedRates);
        tag.putBoolean("tunedSpeed", tunedSpeed);
        tag.putBoolean("cruiseSeen", cruiseSeen);
    }

    public void load(CompoundTag tag) {
        if (!tag.contains("rFf")) {
            return;
        }
        rollFf = tag.getDouble("rFf"); rollP = tag.getDouble("rP"); rollI = tag.getDouble("rI");
        rollD = tag.getDouble("rD"); rollSign = tag.getDouble("rS");
        pitchFf = tag.getDouble("pFf"); pitchP = tag.getDouble("pP"); pitchI = tag.getDouble("pI");
        pitchD = tag.getDouble("pD"); pitchSign = tag.getDouble("pS");
        yawFf = tag.getDouble("yFf"); yawP = tag.getDouble("yP"); yawI = tag.getDouble("yI");
        yawD = tag.getDouble("yD"); yawSign = tag.getDouble("yS");
        vMin = tag.getDouble("vMin"); vMax = tag.getDouble("vMax"); cruise = tag.getDouble("cruise");
        climbMax = tag.getDouble("climbMax"); sinkMax = tag.getDouble("sinkMax");
        trimThrottle = tag.getDouble("trimThr"); trimPitch = tag.getDouble("trimPitch");
        climbPitch = tag.contains("climbPitch") ? tag.getDouble("climbPitch") : 0.20;
        sinkPitch = tag.contains("sinkPitch") ? tag.getDouble("sinkPitch") : -0.10;
        sinkPitchGyro = tag.contains("sinkPitchGyro") ? tag.getDouble("sinkPitchGyro") : -1.0;
        tAltP = tag.contains("tAltP") ? tag.getDouble("tAltP") : 0.35;
        tSpdP = tag.contains("tSpdP") ? tag.getDouble("tSpdP") : 0.45;
        tThrFf = tag.contains("tThrFf") ? tag.getDouble("tThrFf") : 0.55;
        tThrP = tag.contains("tThrP") ? tag.getDouble("tThrP") : 0.35;
        tThrI = tag.contains("tThrI") ? tag.getDouble("tThrI") : 0.40;
        tBalW = tag.contains("tBalW") ? tag.getDouble("tBalW") : 0.60;
        tPitchP = tag.contains("tPitchP") ? tag.getDouble("tPitchP") : 1.10;
        tPitchI = tag.contains("tPitchI") ? tag.getDouble("tPitchI") : 0.06;
        tPitchFbR = tag.contains("tPitchFbR") ? tag.getDouble("tPitchFbR") : 1.0;
        tPitchFbRRef = tag.contains("tPitchFbRRef") ? tag.getDouble("tPitchFbRRef") : 0.0;
        tBankThr = tag.contains("tBankThr") ? tag.getDouble("tBankThr") : 0.55;
        tBankSpd = tag.contains("tBankSpd") ? tag.getDouble("tBankSpd") : 0.50;
        eNormClimb = tag.contains("eNormClimb") ? tag.getDouble("eNormClimb") : 0.0;
        identSpeed = tag.contains("identV") ? tag.getDouble("identV") : 0.0;
        rollFfRef = tag.contains("rFfRef") ? tag.getDouble("rFfRef") : 0.0;
        pitchFfRef = tag.contains("pFfRef") ? tag.getDouble("pFfRef") : 0.0;
        yawFfRef = tag.contains("yFfRef") ? tag.getDouble("yFfRef") : 0.0;
        attPRoll = tag.contains("attPR") ? tag.getDouble("attPR") : 1.4;
        attPPitch = tag.contains("attPP") ? tag.getDouble("attPP") : 1.2;
        tTime = tag.contains("tTime") ? tag.getDouble("tTime") : 5.0;
        alphaMax = tag.contains("alphaMax") ? tag.getDouble("alphaMax") : Math.toRadians(18.0);
        identPress = tag.contains("identP") ? tag.getDouble("identP") : 0.0;
        rollIdB = tag.getDouble("rIdB"); rollIdA = tag.getDouble("rIdA");
        pitchIdB = tag.getDouble("pIdB"); pitchIdA = tag.getDouble("pIdA");
        pitchIdM = tag.getDouble("pIdM");
        aoaZero = tag.contains("aoaZero") ? tag.getDouble("aoaZero") : Double.NaN;
        envPress = tag.getDouble("envP");
        vMaxAuth = tag.getBoolean("vMaxAuth");
        yawIdB = tag.getDouble("yIdB"); yawIdA = tag.getDouble("yIdA");
        idGeom = tag.getInt("idGeom") & 7;
        liftC0 = tag.getDouble("liftC0"); liftC1 = tag.getDouble("liftC1"); liftC2 = tag.getDouble("liftC2");
        thrustAcc = tag.getDouble("thrustAcc");
        standHeight = tag.contains("standH") ? tag.getDouble("standH") : Double.NaN;
        rudSide = tag.contains("rudSide") ? tag.getDouble("rudSide") : Double.NaN;
        if (!Double.isFinite(rudSide) || rudSide < 0.0) {
            rudSide = Double.NaN;
        }
        rudRoll = tag.contains("rudRoll") ? tag.getDouble("rudRoll") : Double.NaN;
        if (!Double.isFinite(rudRoll) || rudRoll < 0.0) {
            rudRoll = Double.NaN;
        }
        lawKind = tag.getInt("lawKind");
        trimA = tag.contains("trimA") ? tag.getDouble("trimA") : Double.NaN;
        trimB = tag.contains("trimB") ? tag.getDouble("trimB") : Double.NaN;
        trimLayout = tag.contains("trimL") && tag.getDouble("trimL") < 0.0 ? -1.0 : 1.0;
        elevTrim = tag.getDouble("elevTrim");
        turnRadius = tag.contains("turnR") ? tag.getDouble("turnR") : 0.0;
        turnBank = tag.contains("turnB") ? tag.getDouble("turnB") : 0.0;
        if (!(turnBank > 0.05 && turnBank < 1.2)) {
            turnBank = 0.0;
        }
        turnSpeed = tag.contains("turnV") ? tag.getDouble("turnV") : 0.0;
        bankSink = tag.contains("bankSink") ? tag.getDouble("bankSink") : 0.0;
        accelMax = tag.contains("accMax") ? tag.getDouble("accMax") : 1.2;
        decelIdle = tag.contains("decIdle") ? tag.getDouble("decIdle") : 1.2;
        gyroRollAuto = tag.contains("gyroR") ? tag.getDouble("gyroR") : 15.0;
        gyroPitchAuto = tag.contains("gyroP") ? tag.getDouble("gyroP") : 15.0;
        deflRoll = tag.contains("deflR") ? tag.getDouble("deflR") : 30.0;
        deflPitch = tag.contains("deflP") ? tag.getDouble("deflP") : 25.0;
        deflYaw = tag.contains("deflY") ? tag.getDouble("deflY") : 20.0;
        pressReal = tag.getBoolean("pressReal");
        tunedRates = tag.getBoolean("tunedRates");
        tunedSpeed = tag.getBoolean("tunedSpeed");
        cruiseSeen = tag.getBoolean("cruiseSeen");
        if (!tunedRates && identSpeed < 1.0) {
            identSpeed = DEFAULT_IDENT_SPEED;
            identPress = DEFAULT_IDENT_PRESS;
        }
        // an untuned save on the old soft defaults takes the new ones
        if (!tunedRates && rollFf == 0.25 && rollP == 0.20 && pitchFf == 0.30 && pitchP == 0.24) {
            FlightGains fresh = new FlightGains();
            rollFf = fresh.rollFf; rollP = fresh.rollP; rollI = fresh.rollI; rollD = fresh.rollD;
            pitchFf = fresh.pitchFf; pitchP = fresh.pitchP; pitchI = fresh.pitchI; pitchD = fresh.pitchD;
        }
        sanitize();
    }

    public void sanitize() {
        // wide bounds as a weak axis has a true FF above 2 and P I and D follow it
        rollFf = sane(rollFf, 0.25, 0.02, 6.0);
        pitchFf = sane(pitchFf, 0.30, 0.02, 6.0);
        yawFf = sane(yawFf, 0.20, 0.02, 6.0);
        rollP = sane(rollP, 0.20, 0.02, 6.0);
        pitchP = sane(pitchP, 0.24, 0.02, 6.0);
        yawP = sane(yawP, 0.15, 0.0, 6.0);
        rollI = sane(rollI, 0.12, 0.0, 3.0);
        pitchI = sane(pitchI, 0.14, 0.0, 3.0);
        yawI = sane(yawI, 0.05, 0.0, 2.0);
        rollD = sane(rollD, 0.006, 0.0, 0.8);
        pitchD = sane(pitchD, 0.007, 0.0, 0.8);
        yawD = sane(yawD, 0.0, 0.0, 0.8);
        rollSign = Double.isFinite(rollSign) && rollSign < 0 ? -1.0 : 1.0;
        pitchSign = Double.isFinite(pitchSign) && pitchSign < 0 ? -1.0 : 1.0;
        yawSign = Double.isFinite(yawSign) && yawSign < 0 ? -1.0 : 1.0;
        vMax = sane(vMax, 30.0, 8.0, 200.0);
        vMin = sane(vMin, 8.0, 3.0, vMax * 0.8);
        cruise = sane(cruise, vMax * 0.72, cruiseFloor(), vMax);
        climbMax = sane(climbMax, 6.0, 1.0, 60.0);
        sinkMax = sane(sinkMax, 5.0, 1.0, 60.0);
        trimThrottle = sane(trimThrottle, 0.55, 0.1, 1.0);
        // wide enough for an airframe that trims nose-down and still holds height
        trimPitch = sane(trimPitch, 0.02, -0.30, 0.30);
        climbPitch = sane(climbPitch, 0.20, -0.30, 0.50);
        sinkPitch = sane(sinkPitch, -0.10, -0.50, 0.20);
        sinkPitchGyro = sane(sinkPitchGyro, -1.0, -1.0, 15.0);
        tAltP = sane(tAltP, 0.35, 0.05, 1.60);
        tSpdP = sane(tSpdP, 0.45, 0.05, 2.00);
        tThrFf = sane(tThrFf, 0.55, 0.00, 2.50);
        tThrP = sane(tThrP, 0.35, 0.00, 2.50);
        tThrI = sane(tThrI, 0.40, 0.00, 3.00);
        tBalW = sane(tBalW, 0.60, 0.00, 2.00);
        tPitchP = sane(tPitchP, 1.10, 0.10, 6.00);
        tPitchI = sane(tPitchI, 0.06, 0.00, 1.00);
        tPitchFbR = sane(tPitchFbR, 1.0, PITCH_FB_MIN, 1.0);
        tPitchFbRRef = sane(tPitchFbRRef, 0.0, 0.0, 1.0);
        tBankThr = sane(tBankThr, 0.55, 0.00, 3.00);
        tBankSpd = sane(tBankSpd, 0.50, 0.00, 2.00);
        eNormClimb = sane(eNormClimb, 0.0, 0.0, 60.0);
        identSpeed = sane(identSpeed, 0.0, 0.0, 200.0);
        rollFfRef = sane(rollFfRef, 0.0, 0.0, 6.0);
        pitchFfRef = sane(pitchFfRef, 0.0, 0.0, 6.0);
        yawFfRef = sane(yawFfRef, 0.0, 0.0, 6.0);
        attPRoll = sane(attPRoll, 1.4, 0.6, ATT_P_ROLL_MAX);
        attPPitch = sane(attPPitch, 1.2, 0.6, ATT_P_PITCH_MAX);
        tTime = sane(tTime, 5.0, 3.0, 12.0);
        alphaMax = sane(alphaMax, Math.toRadians(18.0), Math.toRadians(6.0), Math.toRadians(35.0));
        identPress = sane(identPress, 0.0, 0.0, 1.5);
        rollIdB = sane(rollIdB, 0.0, -10.0, 10.0);
        pitchIdB = sane(pitchIdB, 0.0, -10.0, 10.0);
        elevTrim = sane(elevTrim, 0.0, -0.9, 0.9);
        liftC0 = sane(liftC0, 0.0, -0.5, 20.0);
        lawKind = lawKind == 1 ? 1 : 0;
        if (!Double.isFinite(trimA) || !Double.isFinite(trimB) || Math.abs(trimA) > 5.0 || Math.abs(trimB) > 50.0) {
            trimA = Double.NaN;
            trimB = Double.NaN;
        }
        trimLayout = trimLayout < 0.0 ? -1.0 : 1.0;
        liftC1 = sane(liftC1, 0.0, 0.0, 50.0);
        liftC2 = sane(liftC2, 0.0, 0.0, 5.0);
        thrustAcc = sane(thrustAcc, 0.0, 0.0, 80.0);
        if (!Double.isFinite(standHeight) || standHeight < -3.0 || standHeight > 20.0) {
            standHeight = Double.NaN;
        }
        pitchIdM = sane(pitchIdM, 0.0, -50.0, 50.0);
        if (!Double.isNaN(aoaZero)) {
            aoaZero = sane(aoaZero, Double.NaN, -0.6, 0.6);
        }
        envPress = sane(envPress, 0.0, 0.0, 1.5);
        yawIdB = sane(yawIdB, 0.0, -10.0, 10.0);
        yawIdA = sane(yawIdA, 0.0, 0.0, 40.0);
        rollIdA = sane(rollIdA, 0.0, 0.0, 40.0);
        pitchIdA = sane(pitchIdA, 0.0, 0.0, 40.0);
        turnRadius = sane(turnRadius, 0.0, 0.0, 3000.0);
        turnSpeed = sane(turnSpeed, 0.0, 0.0, 200.0);
        bankSink = sane(bankSink, 0.0, 0.0, 30.0);
        accelMax = sane(accelMax, 1.2, 0.2, 40.0);
        decelIdle = sane(decelIdle, 1.2, 0.2, 40.0);
        gyroRollAuto = Math.rint(sane(gyroRollAuto, 15.0, 1.0, 15.0));
        gyroPitchAuto = Math.rint(sane(gyroPitchAuto, 15.0, 1.0, 15.0));
        // same bounds the block applies to a hand-entered limit
        deflRoll = sane(deflRoll, 30.0, 5.0, 80.0);
        deflPitch = sane(deflPitch, 25.0, 5.0, 80.0);
        deflYaw = sane(deflYaw, 20.0, 5.0, 80.0);
    }

    public static final double PITCH_FB_MIN = 0.10;

    private static double sane(double value, double fallback, double min, double max) {
        return Double.isFinite(value) ? FlightState.clamp(value, min, max) : fallback;
    }

    public void forgetTune() {
        double rs = rollSign, ps = pitchSign, ys = yawSign;
        double dr = deflRoll, dp = deflPitch, dy = deflYaw;
        double gr = gyroRollAuto, gp = gyroPitchAuto, stand = standHeight;
        boolean flown = tunedSpeed || cruiseSeen;
        double was = cruise, thr = trimThrottle, elev = elevTrim;
        int law = lawKind;
        CompoundTag tag = new CompoundTag();
        new FlightGains().save(tag);
        load(tag);
        rollSign = rs;
        pitchSign = ps;
        yawSign = ys;
        deflRoll = dr;
        deflPitch = dp;
        deflYaw = dy;
        gyroRollAuto = gr;
        gyroPitchAuto = gp;
        standHeight = stand;
        lawKind = law;
        pressReal = true;
        if (flown) {
            cruise = was;
            vMin = 0.7 * was;
            vMax = 1.3 * was;
            trimThrottle = thr;
            elevTrim = elev;
            cruiseSeen = true;
            sanitize();
        }
    }

    public FlightGains copy() {
        FlightGains gains = new FlightGains();
        CompoundTag tag = new CompoundTag();
        save(tag);
        gains.load(tag);
        return gains;
    }
}
