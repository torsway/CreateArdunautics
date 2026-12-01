package com.createardunautics.autopilot;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PLAN map tiles sampled from region files on a background pool without loading chunks
 */
public final class MapTileBuilder {

    public static final int TILE_SIZE = 128;

    public static final ExecutorService MAP_POOL = Executors.newFixedThreadPool(3, runnable -> {
        Thread thread = new Thread(runnable, "createardunautics-mapworker");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY + 1);
        return thread;
    });
    public static final AtomicInteger QUEUED = new AtomicInteger();
    public static final int MAX_QUEUED = 64;

    private static final int MAX_KEPT = 128;
    private static final Map<String, Samples> KEPT = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Samples> eldest) {
            return size() > MAX_KEPT;
        }
    };

    private MapTileBuilder() {
    }

    public static void clear() {
        synchronized (KEPT) {
            KEPT.clear();
        }
    }

    /** What a tile's colours are worked out from and a changed chunk is patched into */
    private static final class Samples {
        final byte[] color = new byte[TILE_SIZE * TILE_SIZE];
        final byte[] water = new byte[TILE_SIZE * TILE_SIZE];
        final short[] height = new short[TILE_SIZE * TILE_SIZE];
        int stamp = -1;

        void read(MapRegionReader.Columns columns, int cx, int cz, int x0, int z0, int step) {
            int firstI = Math.max(0, Math.ceilDiv((cx << 4) - x0, step));
            int endI = Math.min(TILE_SIZE, Math.ceilDiv(((cx + 1) << 4) - x0, step));
            int firstJ = Math.max(0, Math.ceilDiv((cz << 4) - z0, step));
            int endJ = Math.min(TILE_SIZE, Math.ceilDiv(((cz + 1) << 4) - z0, step));
            for (int j = firstJ; j < endJ; j++) {
                for (int i = firstI; i < endI; i++) {
                    int sample = j * TILE_SIZE + i;
                    if (columns == null) {
                        color[sample] = 0;
                        continue;
                    }
                    int idx = (((z0 + j * step) & 15) << 4) | ((x0 + i * step) & 15);
                    color[sample] = columns.colorId[idx];
                    water[sample] = columns.waterDepth[idx];
                    height[sample] = columns.height[idx];
                }
            }
        }

        byte[] colors() {
            byte[] out = new byte[TILE_SIZE * TILE_SIZE];
            int[] prevHeights = new int[TILE_SIZE];
            Arrays.fill(prevHeights, Integer.MIN_VALUE);
            for (int j = 0; j < TILE_SIZE; j++) {
                for (int i = 0; i < TILE_SIZE; i++) {
                    int sample = j * TILE_SIZE + i;
                    int colorId = color[sample] & 0xFF;
                    if (colorId == 0) {
                        prevHeights[i] = Integer.MIN_VALUE;
                        continue;
                    }
                    int depth = water[sample];
                    int brightness;
                    if (depth > 0) {
                        brightness = depth < 2 ? 2 : depth < 6 ? 1 : 0;
                    } else {
                        int prev = prevHeights[i];
                        brightness = prev == Integer.MIN_VALUE ? 1 : height[sample] > prev ? 2 : height[sample] < prev ? 0 : 1;
                    }
                    prevHeights[i] = height[sample];
                    out[sample] = (byte) (colorId * 4 + brightness);
                }
            }
            return out;
        }
    }

    private interface ChunkVisit {
        void at(int cx, int cz, int written);
    }

    private static void eachChunk(Path regionDir, int x0, int z0, int step, ChunkVisit visit) {
        int span = TILE_SIZE * step;
        int minCx = x0 >> 4;
        int maxCx = (x0 + span - 1) >> 4;
        int minCz = z0 >> 4;
        int maxCz = (z0 + span - 1) >> 4;
        for (int rz = minCz >> 5; rz <= maxCz >> 5; rz++) {
            for (int rx = minCx >> 5; rx <= maxCx >> 5; rx++) {
                int[] writes = MapRegionReader.writes(regionDir, rx, rz);
                for (int cz = Math.max(minCz, rz << 5); cz <= Math.min(maxCz, (rz << 5) | 31); cz++) {
                    for (int cx = Math.max(minCx, rx << 5); cx <= Math.min(maxCx, (rx << 5) | 31); cx++) {
                        visit.at(cx, cz, writes[MapRegionReader.slot(cx, cz)]);
                    }
                }
            }
        }
    }

    // seconds of the last write to any chunk under the tile
    public static int stamp(Path regionDir, int x0, int z0, int step) {
        int[] newest = {0};
        eachChunk(regionDir, x0, z0, step, (cx, cz, written) -> newest[0] = Math.max(newest[0], written));
        // whole seconds so a tile is not up to date until its second is safely over
        return Math.min(newest[0], (int) (System.currentTimeMillis() / 1000L) - 2);
    }

    public static byte[] build(Path regionDir, int x0, int z0, int step, int stamp) {
        Samples samples;
        synchronized (KEPT) {
            samples = KEPT.computeIfAbsent(regionDir + ":" + x0 + ":" + z0 + ":" + step, key -> new Samples());
        }
        synchronized (samples) {
            int known = samples.stamp;
            eachChunk(regionDir, x0, z0, step, (cx, cz, written) -> {
                if (written > known) {
                    samples.read(MapRegionReader.get(regionDir, cx, cz), cx, cz, x0, z0, step);
                }
            });
            samples.stamp = Math.max(known, stamp);
            return samples.colors();
        }
    }
}
