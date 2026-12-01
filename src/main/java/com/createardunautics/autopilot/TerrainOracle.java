package com.createardunautics.autopilot;

import com.createardunautics.core.CrashGuard;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Surface heights for terrain avoidance whether or not the chunks are loaded
 */
public final class TerrainOracle {

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "createardunautics-terrain");
        thread.setDaemon(true);
        return thread;
    });

    private static final int CACHE_MAX = 8192;
    private static final Map<String, short[]> HEIGHTS = new LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, short[]> eldest) {
            return size() > CACHE_MAX;
        }
    };
    private static final Set<String> PENDING = ConcurrentHashMap.newKeySet();
    private static final int MAX_PENDING = 96;
    private static final Map<ResourceKey<Level>, Path> REGION_DIRS = new ConcurrentHashMap<>();

    private TerrainOracle() {
    }

    public static Path regionDir(ServerLevel level) {
        return REGION_DIRS.computeIfAbsent(level.dimension(), key -> DimensionType
                .getStorageFolder(key, level.getServer().getWorldPath(LevelResource.ROOT))
                .resolve("region"));
    }

    public static void clear() {
        REGION_DIRS.clear();
        PENDING.clear();
        synchronized (HEIGHTS) {
            HEIGHTS.clear();
        }
    }

    // server thread only and NaN until the chunk is loaded or read from disk
    public static double surfaceY(ServerLevel level, Path regionDir, double x, double z) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int cx = bx >> 4;
        int cz = bz >> 4;
        int idx = ((bz & 15) << 4) | (bx & 15);
        String key = level.dimension().location() + ":" + cx + ":" + cz;

        short[] cached;
        synchronized (HEIGHTS) {
            cached = HEIGHTS.get(key);
        }
        if (cached != null) {
            return cached[idx];
        }
        // a loaded chunk answers first in the same units as the disk so unsaved terrain counts
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk != null) {
            short[] heights = new short[256];
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    heights[(lz << 4) | lx] =
                            (short) chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                }
            }
            put(key, heights);
            return heights[idx];
        }
        request(key, regionDir, cx, cz);
        return Double.NaN;
    }

    public static void warm(ServerLevel level, Path regionDir, double x, double z) {
        surfaceY(level, regionDir, x, z);
    }

    private static void put(String key, short[] heights) {
        synchronized (HEIGHTS) {
            HEIGHTS.put(key, heights);
        }
    }

    private static void request(String key, Path regionDir, int cx, int cz) {
        if (PENDING.size() >= MAX_PENDING || !PENDING.add(key)) {
            return;
        }
        try {
            POOL.execute(() -> {
                try {
                    MapRegionReader.Columns columns = MapRegionReader.get(regionDir, cx, cz);
                    if (columns != null) {
                        put(key, columns.surfaceY.clone());
                    }
                } catch (Throwable t) {
                    CrashGuard.rethrowIfFatal(t);
                } finally {
                    PENDING.remove(key);
                }
            });
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            PENDING.remove(key);
        }
    }
}
