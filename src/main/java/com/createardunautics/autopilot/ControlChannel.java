package com.createardunautics.autopilot;

import com.createardunautics.core.Lang;
import java.util.Locale;
import net.minecraft.network.chat.MutableComponent;

/** Output channels an autopilot exposes to its bound controller blocks */
public enum ControlChannel {
    PITCH,
    ROLL,
    YAW,
    THROTTLE;

    public MutableComponent label() {
        return Lang.tr("channel." + name().toLowerCase(Locale.ROOT));
    }
}
