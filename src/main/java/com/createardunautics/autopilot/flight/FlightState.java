package com.createardunautics.autopilot.flight;

/**
 * Flight state in rad with nose up and roll right positive and yaw clockwise from north
 */
public final class FlightState {

    public double fwdX, fwdY, fwdZ;
    public double upX, upY, upZ;
    public double rightX, rightY, rightZ;

    public double posX, posY, posZ;
    public double velX, velY, velZ;

    public double roll, pitch, yaw;
    public double p, q, r;               // body rates rad/s signed like the angles
    public double speed;                 // m/s like every speed here
    public double groundSpeed;
    public double climbRate;
    public double sideslip;              // share of the velocity to the right
    public double track;
    // rad and the nose above the velocity is positive
    public double aoa;
    public double pressure = 1.0;
    // change of ln pressure per metre up
    public double pressureSlope;
    public AeroLaw law = AeroLaw.SABLE;

    public double pressureAt(double y) {
        return clamp(pressure * Math.exp(clamp(pressureSlope * (y - posY), -3.0, 3.0)), PRESSURE_FLOOR, 4.0);
    }

    // gains are divided by the pressure
    private static final double PRESSURE_FLOOR = 0.15;
    // rad/s about the world vertical not differenced because snapshots can repeat
    public double yawRateWorld;
    public boolean snapFresh;
    private long snapTime = Long.MIN_VALUE;

    public long snapTime() {
        return snapTime;
    }

    public void update(FlightSnapshot s) {
        posX = s.posX(); posY = s.posY(); posZ = s.posZ();
        velX = s.velX(); velY = s.velY(); velZ = s.velZ();

        double[] f = s.rotate(s.noseX(), s.noseY(), s.noseZ());
        fwdX = f[0]; fwdY = f[1]; fwdZ = f[2];
        double[] u = s.rotate(0.0, 1.0, 0.0);
        upX = u[0]; upY = u[1]; upZ = u[2];
        rightX = fwdY * upZ - fwdZ * upY;
        rightY = fwdZ * upX - fwdX * upZ;
        rightZ = fwdX * upY - fwdY * upX;

        pitch = Math.asin(clamp(fwdY, -1.0, 1.0));
        roll = Math.atan2(-rightY, upY);
        yaw = Math.atan2(fwdX, -fwdZ);

        snapFresh = s.gameTime() != snapTime;
        snapTime = s.gameTime();
        yawRateWorld = -s.angY();        // clockwise like yaw and track
        p = s.angX() * fwdX + s.angY() * fwdY + s.angZ() * fwdZ;
        q = s.angX() * rightX + s.angY() * rightY + s.angZ() * rightZ;
        r = -(s.angX() * upX + s.angY() * upY + s.angZ() * upZ);

        speed = Math.sqrt(velX * velX + velY * velY + velZ * velZ);
        groundSpeed = Math.sqrt(velX * velX + velZ * velZ);
        climbRate = velY;
        track = groundSpeed > 0.5 ? Math.atan2(velX, -velZ) : yaw;
        double lateral = velX * rightX + velY * rightY + velZ * rightZ;
        sideslip = speed > 2.0 ? lateral / speed : 0.0;
        double along = velX * fwdX + velY * fwdY + velZ * fwdZ;
        double normal = velX * upX + velY * upY + velZ * upZ;
        aoa = speed > 2.0 ? Math.atan2(-normal, Math.max(along, 0.1)) : 0.0;
        double here = s.pressure();
        double above = s.pressureAbove();
        pressure = Double.isFinite(here) ? clamp(here, PRESSURE_FLOOR, 4.0) : 1.0;
        pressureSlope = Double.isFinite(above) && here > 0.02 && above > 0.02
                ? clamp(Math.log(above / here) / FlightSnapshot.PRESSURE_STEP, -0.05, 0.05) : 0.0;
        law = s.law() != null ? s.law() : AeroLaw.SABLE;
    }

    // Sable's default pressure curve for when the game cannot be asked
    public static double airPressure(double y) {
        double p = Math.exp(-0.004 * (y - SEA_LEVEL));
        if (y > 280.0) {
            double t = clamp((320.0 - y) / 40.0, 0.0, 1.0);
            p *= t * t * (3.0 - 2.0 * t);
        }
        return clamp(p, 0.15, 1.5);
    }

    private static final double SEA_LEVEL = 63.0;

    public static double wrapAngle(double a) {
        while (a > Math.PI) {
            a -= 2.0 * Math.PI;
        }
        while (a < -Math.PI) {
            a += 2.0 * Math.PI;
        }
        return a;
    }

    public static double clamp(double v, double min, double max) {
        return v < min ? min : Math.min(v, max);
    }
}
