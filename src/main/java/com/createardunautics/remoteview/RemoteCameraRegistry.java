package com.createardunautics.remoteview;

import com.createardunautics.autopilot.SubLevelKey;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Live cameras by id because a camera on a ship changes its position on every assembly
 */
public final class RemoteCameraRegistry {

    private static final Map<UUID, java.util.Set<RemoteCameraBlockEntity>> CAMERAS = new ConcurrentHashMap<>();

    private RemoteCameraRegistry() {
    }

    public static void register(RemoteCameraBlockEntity camera) {
        CAMERAS.computeIfAbsent(camera.getCameraId(), id -> ConcurrentHashMap.newKeySet()).add(camera);
    }

    public static void unregister(RemoteCameraBlockEntity camera) {
        java.util.Set<RemoteCameraBlockEntity> set = CAMERAS.get(camera.getCameraId());
        if (set == null) {
            return;
        }
        set.remove(camera);
        if (set.isEmpty()) {
            CAMERAS.remove(camera.getCameraId(), set);
        }
    }

    // any live copy because pasted craft share camera ids so monitors use getRemote()
    public static RemoteCameraBlockEntity get(UUID id) {
        java.util.Set<RemoteCameraBlockEntity> set = id == null ? null : CAMERAS.get(id);
        if (set == null) {
            return null;
        }
        for (RemoteCameraBlockEntity camera : set) {
            if (!camera.isRemoved()) {
                return camera;
            }
        }
        return null;
    }

    public static RemoteCameraBlockEntity getRemote(UUID id, UUID craftId, BlockEntity requester) {
        java.util.Set<RemoteCameraBlockEntity> set = id == null ? null : CAMERAS.get(id);
        if (set == null) {
            return null;
        }
        Object ownPlot = requester == null ? null
                : SubLevelKey.of(requester.getLevel(), requester.getBlockPos());
        if (ownPlot != null) {
            for (RemoteCameraBlockEntity camera : set) {
                if (!camera.isRemoved()
                        && SubLevelKey.same(ownPlot, SubLevelKey.of(camera.getLevel(), camera.getBlockPos()))) {
                    return camera;
                }
            }
        }
        if (craftId != null) {
            for (RemoteCameraBlockEntity camera : set) {
                if (!camera.isRemoved()
                        && craftId.equals(SubLevelKey.craftId(camera.getLevel(), camera.getBlockPos()))) {
                    return camera;
                }
            }
            return null;
        }
        return liveCount(id) == 1 ? get(id) : null;
    }

    public static int liveCount(UUID id) {
        java.util.Set<RemoteCameraBlockEntity> set = id == null ? null : CAMERAS.get(id);
        if (set == null) {
            return 0;
        }
        int count = 0;
        for (RemoteCameraBlockEntity camera : set) {
            if (!camera.isRemoved()) {
                count++;
            }
        }
        return count;
    }

    public static void clearAll() {
        CAMERAS.clear();
    }
}
