package com.createardunautics.autopilot;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Server-side registry of live autopilots by UUID which copies of a craft share
 */
public final class AutopilotRegistry {

    private static final Map<UUID, Set<Autopilot2BlockEntity>> LIVE = new ConcurrentHashMap<>();

    private AutopilotRegistry() {
    }

    public static void register(Autopilot2BlockEntity be) {
        LIVE.computeIfAbsent(be.getApId(), id -> ConcurrentHashMap.newKeySet()).add(be);
    }

    public static void unregister(Autopilot2BlockEntity be) {
        Set<Autopilot2BlockEntity> set = LIVE.get(be.getApId());
        if (set == null) {
            return;
        }
        set.remove(be);
        if (set.isEmpty()) {
            LIVE.remove(be.getApId(), set);
        }
    }

    // Returns any live copy so never use it to pick what a link controls
    public static Autopilot2BlockEntity get(UUID id) {
        Set<Autopilot2BlockEntity> set = id == null ? null : LIVE.get(id);
        if (set == null) {
            return null;
        }
        for (Autopilot2BlockEntity be : set) {
            if (!be.isRemoved()) {
                return be;
            }
        }
        return null;
    }

    public static Autopilot2BlockEntity get(UUID id, BlockEntity requester) {
        Set<Autopilot2BlockEntity> set = id == null ? null : LIVE.get(id);
        if (set == null || requester == null) {
            return null;
        }
        Level level = requester.getLevel();
        BlockPos pos = requester.getBlockPos();
        Object wanted = SubLevelKey.of(level, pos);
        Autopilot2BlockEntity onlyCandidate = null;
        int liveCount = 0;
        for (Autopilot2BlockEntity be : set) {
            if (be.isRemoved()) {
                continue;
            }
            liveCount++;
            onlyCandidate = be;
            if (SubLevelKey.same(wanted, SubLevelKey.of(be.getLevel(), be.getBlockPos()))) {
                return be;
            }
        }
        // the plot test only tells copies apart so a lone copy is handed over anyway
        return liveCount == 1 ? onlyCandidate : null;
    }

    // own plot first then only the bound craft so a sibling copy never stands in
    public static Autopilot2BlockEntity getRemote(UUID id, UUID craftId, BlockEntity requester) {
        Set<Autopilot2BlockEntity> set = id == null ? null : LIVE.get(id);
        if (set == null) {
            return null;
        }
        Object ownPlot = requester == null ? null
                : SubLevelKey.of(requester.getLevel(), requester.getBlockPos());
        if (ownPlot != null) {
            for (Autopilot2BlockEntity be : set) {
                if (!be.isRemoved() && SubLevelKey.same(ownPlot, SubLevelKey.of(be.getLevel(), be.getBlockPos()))) {
                    return be;
                }
            }
        }
        if (craftId != null) {
            for (Autopilot2BlockEntity be : set) {
                if (!be.isRemoved() && craftId.equals(SubLevelKey.craftId(be.getLevel(), be.getBlockPos()))) {
                    return be;
                }
            }
            return null;
        }
        return liveCount(id) == 1 ? get(id) : null;
    }

    public static Autopilot2BlockEntity onCraft(UUID craftId) {
        if (craftId == null) {
            return null;
        }
        for (Set<Autopilot2BlockEntity> set : LIVE.values()) {
            for (Autopilot2BlockEntity be : set) {
                if (!be.isRemoved() && craftId.equals(SubLevelKey.craftId(be.getLevel(), be.getBlockPos()))) {
                    return be;
                }
            }
        }
        return null;
    }

    public static int liveCount(UUID id) {
        Set<Autopilot2BlockEntity> set = id == null ? null : LIVE.get(id);
        if (set == null) {
            return 0;
        }
        int count = 0;
        for (Autopilot2BlockEntity be : set) {
            if (!be.isRemoved()) {
                count++;
            }
        }
        return count;
    }

    public static void clearAll() {
        LIVE.clear();
    }
}
