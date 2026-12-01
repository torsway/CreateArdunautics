package com.createardunautics.autopilot.flight;

/**
 * Physics snapshot of the ship under the autopilot in world space with X east Y up Z south
 */
public record FlightSnapshot(
        double posX, double posY, double posZ,          // world position of the autopilot block
        double quatX, double quatY, double quatZ, double quatW, // plot-local to world rotation
        double velX, double velY, double velZ,          // m/s
        double angX, double angY, double angZ,          // rad/s
        double noseX, double noseY, double noseZ,       // nose unit vector in plot space
        long gameTime,
        double pressure,
        double pressureAbove,
        AeroLaw law) {

    public static final double PRESSURE_STEP = 40.0;

    public FlightSnapshot(double posX, double posY, double posZ, double quatX, double quatY, double quatZ, double quatW,
            double velX, double velY, double velZ, double angX, double angY, double angZ,
            double noseX, double noseY, double noseZ, long gameTime) {
        this(posX, posY, posZ, quatX, quatY, quatZ, quatW, velX, velY, velZ, angX, angY, angZ, noseX, noseY, noseZ,
                gameTime, FlightState.airPressure(posY), FlightState.airPressure(posY + PRESSURE_STEP), AeroLaw.SABLE);
    }

    public double[] rotate(double x, double y, double z) {
        double tx = 2.0 * (quatY * z - quatZ * y);
        double ty = 2.0 * (quatZ * x - quatX * z);
        double tz = 2.0 * (quatX * y - quatY * x);
        return new double[] {
                x + quatW * tx + (quatY * tz - quatZ * ty),
                y + quatW * ty + (quatZ * tx - quatX * tz),
                z + quatW * tz + (quatX * ty - quatY * tx)
        };
    }
}
