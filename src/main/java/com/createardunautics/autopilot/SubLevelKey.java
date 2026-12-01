package com.createardunautics.autopilot;

import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/**
 * Which Sable plot and so which craft a block belongs to
 */
public final class SubLevelKey {

    private SubLevelKey() {
    }

    // getPlot only because getIndex takes plot grid coordinates not chunk ones
    public static Object of(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return null;
        }
        try {
            SubLevelContainer container = SubLevelContainer.getContainer(level);
            if (container == null || !container.inBounds(pos)) {
                return null;
            }
            return container.getPlot(new ChunkPos(pos));
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            return null;
        }
    }

    public static boolean same(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    // saved with the craft and new on every copy so a remote link tells copies apart
    public static UUID craftId(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return null;
        }
        try {
            SubLevel craft = Sable.HELPER.getContaining(level, pos);
            return craft == null ? null : craft.getUniqueId();
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            return null;
        }
    }
}
