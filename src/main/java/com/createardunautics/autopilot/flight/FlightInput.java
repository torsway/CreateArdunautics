package com.createardunautics.autopilot.flight;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;

/**
 * One tick of input for the flight core worker passed by value
 */
public record FlightInput(
        FlightSnapshot snapshot,
        ApMode mode,
        List<Waypoint> waypoints,
        Runway runway,
        Limits limits,
        double cruiseOverride,        // m/s and 0 for the learned cruise
        CompoundTag gainsTag,
        long gameTime,
        double approachDist,          // m before the threshold
        double takeoffClimb,          // m above the start
        double dropRadius,            // m horizontal from the last waypoint
        boolean oneWay,
        double terrainFloor,
        boolean allowReattack,
        double reattackDist,          // m past the closest approach
        double attackSpeed,           // m/s and 0 for just above the slowest
        double diveAngleDeg,
        int endAction,
        double loiterRadius,          // m
        int pilotClimb,               // -1 descend 0 hold 1 climb
        int pilotTurn,                // -1 left 0 hold 1 right
        int pilotThrottle,            // -1 less 0 leave 1 more
        double fbwaRoll,              // rad at full stick
        double fbwaPitchUp,           // rad at full stick
        double fbwaPitchDown,         // rad at full stick and positive
        int gyroMode,
        int gyroRollStatic,           // 0 hardest hold to 15 none
        int gyroPitchStatic,
        double stabClimbFactor,
        double tuneAlt,               // m and 0 for the altitude it is at
        boolean gyroCommandable,
        boolean verifyOnly,
        boolean allowGoAround,
        List<List<Waypoint>> planRows,
        Waypoint guidedTarget) {

    public static final int GYRO_NONE = 0;
    public static final int GYRO_STATIC = 1;
    public static final int GYRO_DYNAMIC = 2;
    public static final int GYRO_DYN_PITCH = 3;

    public static final int END_LOITER = 0;
    public static final int END_CYCLE = 1;
    public static final int END_RTL = 2;

    public static final int CMD_WAYPOINT = 0;
    public static final int CMD_TAKEOFF = 1;
    public static final int CMD_OUTPUT = 2;

    /**
     * One row of the flight plan where commands other than a waypoint use y alone
     */
    public record Waypoint(double x, double y, double z, double radius, int command) {

        public Waypoint(double x, double y, double z, double radius) {
            this(x, y, z, radius, CMD_WAYPOINT);
        }

        public boolean isPoint() {
            return command == CMD_WAYPOINT;
        }
    }

    public static List<Waypoint> points(List<Waypoint> plan) {
        return plan.stream().filter(Waypoint::isPoint).toList();
    }

    public static List<List<Waypoint>> rows(List<Waypoint> plan) {
        List<List<Waypoint>> rows = new ArrayList<>();
        List<Waypoint> pending = new ArrayList<>();
        for (Waypoint row : plan) {
            if (row.isPoint()) {
                rows.add(List.copyOf(pending));
                pending.clear();
            } else {
                pending.add(row);
            }
        }
        rows.add(List.copyOf(pending));
        return List.copyOf(rows);
    }

    public List<Waypoint> rowsBefore(int point) {
        return planRows.get(Math.min(point, planRows.size() - 1));
    }

    /** Landing strip touching down at start and rolling towards end at altitude alt */
    public record Runway(double startX, double startZ, double endX, double endZ, double alt) {
        public boolean valid() {
            double dx = endX - startX;
            double dz = endZ - startZ;
            return dx * dx + dz * dz > 100.0;
        }
    }

    /** Largest surface deflection in rad the servo controllers apply per axis */
    public record Limits(double maxPitchDeflection, double maxRollDeflection, double maxYawDeflection) {}
}
