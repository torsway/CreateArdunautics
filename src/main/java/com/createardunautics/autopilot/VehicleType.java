package com.createardunautics.autopilot;

import com.createardunautics.core.Lang;
import java.util.Locale;
import net.minecraft.network.chat.MutableComponent;

/**
 * What an autopilot flies and a new type goes on the end since ordinals are saved
 */
public enum VehicleType {
    PLANE,
    AIRSHIP,
    COPTER,
    ROVER,
    ROCKET;

    public boolean available() {
        return this == PLANE;
    }

    public MutableComponent label() {
        return Lang.tr("vehicle." + name().toLowerCase(Locale.ROOT));
    }

    // null so a block with no type asks for one
    public static VehicleType byOrdinal(int ordinal) {
        VehicleType[] values = values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : null;
    }
}
