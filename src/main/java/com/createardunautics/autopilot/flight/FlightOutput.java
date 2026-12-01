package com.createardunautics.autopilot.flight;

import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;

/**
 * One step's result from the flight core with surfaces -1 to 1 and throttle 0 to 1
 */
public record FlightOutput(
        double aileron,
        double elevator,
        double rudder,
        double throttle,
        ApMode newMode,
        int wpIndex,
        Component phase,
        Component status,
        boolean tunedRates,
        boolean tunedSpeed,
        double speed,
        double altitude,
        double distToTarget,
        CompoundTag gainsTag,
        boolean dropActive,
        double distToRunway,         // m and -1 with no runway
        boolean needRetune,
        boolean liftExcess,
        int gyroRoll,                // gyro signal from 0 hardest hold to 15 off
        int gyroPitch,
        // autotune's travel limits and 0 keeps the block's own
        double limitRollDeg,
        double limitPitchDeg,
        double limitYawDeg,
        List<Integer> outputs) {

    public static FlightOutput neutral(ApMode mode) {
        return new FlightOutput(0.0, 0.0, 0.0, 0.0, mode, 0, Component.empty(), Component.empty(), false, false,
                0.0, 0.0, 0.0, null,
                false, -1.0, false, false, 15, 15, 0.0, 0.0, 0.0, List.of());
    }
}
