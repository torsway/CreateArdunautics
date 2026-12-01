package com.createardunautics.core;

import com.createardunautics.CreateArdunautics;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Converts a Sable plot position to world coordinates or keeps it when that fails
 */
public final class SableSpace {

    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private SableSpace() {
    }

    public static Vec3 toWorld(Level level, Vec3 pos) {
        try {
            return dev.ryanhcode.sable.Sable.HELPER.projectOutOfSubLevel(level, pos);
        } catch (Throwable t) {
            if (WARNED.compareAndSet(false, true)) {
                CreateArdunautics.LOGGER.warn(
                        "[createardunautics] sub-level projection failed, using raw coordinates", t);
            }
            return pos;
        }
    }
}
