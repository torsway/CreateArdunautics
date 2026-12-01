package com.createardunautics.autopilot.flight;

import com.createardunautics.core.Lang;
import java.util.Locale;
import net.minecraft.network.chat.MutableComponent;

/** Autopilot top-level modes whose ordinals are saved in NBT and sent in payloads */
public enum ApMode {
    OFF,
    FBWB,
    AUTO,
    TAKEOFF,
    LAND,
    AUTOTUNE,
    RECOVER,
    // appended so the ordinals already saved keep their meaning
    LOITER,
    GUIDED,
    FBWA;

    public MutableComponent label() {
        return Lang.tr("mode." + name().toLowerCase(Locale.ROOT));
    }

    public static ApMode byOrdinal(int ordinal) {
        ApMode[] values = values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : OFF;
    }
}
