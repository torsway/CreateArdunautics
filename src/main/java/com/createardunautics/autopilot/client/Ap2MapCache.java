package com.createardunautics.autopilot.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.createardunautics.autopilot.Autopilot2Networking;
import com.createardunautics.autopilot.MapTileBuilder;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Client-side tile cache for the two map tabs
 */
public final class Ap2MapCache {

    private static final int MAX_TILES = 640;              // the whole map zoomed out on explored land
    private static final int MAX_IN_FLIGHT = 16;
    private static final long RETRY_MS = 10_000;
    private static final long CHECK_MIN_MS = 2_000;
    private static final long CHECK_MAX_MS = 45_000;
    private static final long CHECK_MAX_HOLES_MS = 8_000;
    private static final int NO_STAMP = -1;

    private static final int TILE_BYTES = MapTileBuilder.TILE_SIZE * MapTileBuilder.TILE_SIZE;
    private static final int FILE_BYTES = TILE_BYTES + Integer.BYTES;
    private static final String ROOT = "createardunautics_map";
    private static final String WORLDS = "worlds";

    private static final java.util.concurrent.ExecutorService DISK_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "createardunautics-mapdisk");
                t.setDaemon(true);
                return t;
            });
    private static final Set<Long> DISK_PENDING = new HashSet<>();

    private static final class Tile {
        DynamicTexture texture;
        ResourceLocation location;
        int stamp = NO_STAMP;
        long lastUsed;
        long nextCheck;
        long interval = CHECK_MIN_MS;
        boolean holes = true;
    }

    private static final Map<Long, Tile> TILES = new HashMap<>();
    private static final Map<Long, Long> REQUESTED = new HashMap<>();
    private static int textureSeq;
    private static Path folder;
    private static int session;
    private static boolean oldLayoutGone;

    private Ap2MapCache() {
    }

    public static void enter(UUID world) {
        leave();
        Minecraft mc = Minecraft.getInstance();
        Path root = mc.gameDirectory.toPath().resolve(ROOT);
        folder = root.resolve(WORLDS).resolve(world.toString())
                .resolve(mc.level.dimension().location().toString().replace(':', '_'));
        if (!oldLayoutGone) {
            oldLayoutGone = true;
            DISK_POOL.execute(() -> dropOldLayout(root));
        }
    }

    public static void leave() {
        session++;
        folder = null;
        TextureManager textures = Minecraft.getInstance().getTextureManager();
        for (Tile tile : TILES.values()) {
            if (tile.location != null) {
                textures.release(tile.location);
            }
        }
        TILES.clear();
        REQUESTED.clear();
        DISK_PENDING.clear();
    }

    private static void dropOldLayout(Path root) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var entries = Files.list(root)) {
            for (Path old : entries.filter(entry -> !entry.endsWith(WORLDS)).toList()) {
                List<Path> files;
                try (var walk = Files.walk(old)) {
                    files = walk.sorted(Comparator.reverseOrder()).toList();
                }
                for (Path file : files) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static int tileWorldSize(int step) {
        return MapTileBuilder.TILE_SIZE * step;
    }

    public static int stepForScale(double mapScale) {
        return mapScale >= 0.5 ? 1 : 8;
    }

    private static long key(int x0, int z0, int step) {
        long tx = Math.floorDiv(x0, tileWorldSize(step));
        long tz = Math.floorDiv(z0, tileWorldSize(step));
        return (tx & 0xFFFFFL) | ((tz & 0xFFFFFL) << 20) | ((long) Integer.numberOfTrailingZeros(step) << 40);
    }

    public static ResourceLocation getOrRequest(int x0, int z0, int step) {
        if (folder == null) {
            return null;
        }
        long key = key(x0, z0, step);
        Tile tile = TILES.get(key);
        if (tile == null) {
            loadFromDisk(key, x0, z0, step);
            return null;
        }
        long now = System.currentTimeMillis();
        tile.lastUsed = now;
        if (now >= tile.nextCheck) {
            request(key, tile, x0, z0, step, now);
        }
        return tile.location;
    }

    private static Path file(int x0, int z0, int step) {
        int tileWorld = tileWorldSize(step);
        long tx = Math.floorDiv(x0, tileWorld);
        long tz = Math.floorDiv(z0, tileWorld);
        return folder.resolve("s" + step).resolve(tx + "_" + tz + ".bin");
    }

    private static void loadFromDisk(long key, int x0, int z0, int step) {
        if (!DISK_PENDING.add(key)) {
            return;
        }
        Path file = file(x0, z0, step);
        int asked = session;
        DISK_POOL.execute(() -> {
            byte[] bytes = null;
            try {
                if (Files.isRegularFile(file)) {
                    bytes = Files.readAllBytes(file);
                }
            } catch (Exception ignored) {
            }
            byte[] data = bytes;
            Minecraft.getInstance().execute(() -> {
                if (asked != session) {
                    return;
                }
                DISK_PENDING.remove(key);
                Tile tile = new Tile();
                tile.lastUsed = System.currentTimeMillis();
                TILES.put(key, tile);
                if (data != null && data.length == FILE_BYTES) {
                    tile.stamp = ByteBuffer.wrap(data).getInt(TILE_BYTES);
                    show(tile, data);
                }
                evictIfNeeded();
            });
        });
    }

    private static void request(long key, Tile tile, int x0, int z0, int step, long now) {
        Long lastRequest = REQUESTED.get(key);
        if (lastRequest != null && now - lastRequest < RETRY_MS) {
            return;
        }
        REQUESTED.values().removeIf(time -> now - time >= RETRY_MS);
        if (REQUESTED.size() >= MAX_IN_FLIGHT) {
            return;
        }
        REQUESTED.put(key, now);
        PacketDistributor.sendToServer(new Autopilot2Networking.MapTileRequestPayload(x0, z0, step, tile.stamp));
    }

    public static void onTileData(Autopilot2Networking.MapTileDataPayload payload) {
        if (folder == null) {
            return;
        }
        long key = key(payload.x0(), payload.z0(), payload.step());
        REQUESTED.remove(key);
        Tile tile = TILES.get(key);
        byte[] colors = payload.colors();
        if (tile == null || (colors.length != 0 && colors.length != TILE_BYTES)) {
            return;
        }
        if (colors.length == 0) {
            tile.interval = Math.min(tile.interval * 2, tile.holes ? CHECK_MAX_HOLES_MS : CHECK_MAX_MS);
        } else {
            tile.interval = CHECK_MIN_MS;
            tile.stamp = payload.stamp();
            show(tile, colors);
            save(payload, tile);
        }
        tile.nextCheck = System.currentTimeMillis() + tile.interval;
    }

    private static void save(Autopilot2Networking.MapTileDataPayload payload, Tile tile) {
        if (tile.location == null) {
            return;                                // nothing here yet so nothing worth a file
        }
        Path file = file(payload.x0(), payload.z0(), payload.step());
        byte[] bytes = ByteBuffer.allocate(FILE_BYTES).put(payload.colors()).putInt(tile.stamp).array();
        DISK_POOL.execute(() -> {
            try {
                Files.createDirectories(file.getParent());
                Files.write(file, bytes);
            } catch (Exception ignored) {
            }
        });
    }

    private static void show(Tile tile, byte[] colors) {
        int filled = 0;
        for (int i = 0; i < TILE_BYTES; i++) {
            if (colors[i] != 0) {
                filled++;
            }
        }
        tile.holes = filled < TILE_BYTES;
        if (filled == 0 && tile.texture == null) {
            return;                                // the map's own background says the same
        }
        int size = MapTileBuilder.TILE_SIZE;
        NativeImage image = tile.texture != null ? tile.texture.getPixels() : new NativeImage(size, size, true);
        for (int j = 0; j < size; j++) {
            for (int i = 0; i < size; i++) {
                int packed = colors[j * size + i] & 0xFF;
                // nothing generated stays see-through over the map's own background
                image.setPixelRGBA(i, j, packed == 0 ? 0 : MapColor.getColorFromPackedId(packed) | 0xFF000000);
            }
        }
        if (tile.texture == null) {
            tile.texture = new DynamicTexture(image);
            tile.location = ResourceLocation.fromNamespaceAndPath("createardunautics", "ap2_map/" + textureSeq++);
            Minecraft.getInstance().getTextureManager().register(tile.location, tile.texture);
        } else {
            tile.texture.upload();
        }
    }

    private static void evictIfNeeded() {
        while (TILES.size() > MAX_TILES) {
            long oldestKey = 0;
            long oldestUse = Long.MAX_VALUE;
            for (Map.Entry<Long, Tile> entry : TILES.entrySet()) {
                if (entry.getValue().lastUsed < oldestUse) {
                    oldestUse = entry.getValue().lastUsed;
                    oldestKey = entry.getKey();
                }
            }
            Tile removed = TILES.remove(oldestKey);
            if (removed != null && removed.location != null) {
                Minecraft.getInstance().getTextureManager().release(removed.location);
            }
        }
    }
}
