package com.createardunautics.autopilot;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * Reads surface columns straight from region files without loading chunks
 */
public final class MapRegionReader {

    /** 16x16 surface columns of one chunk */
    public static final class Columns {
        // where the map color was found up to 24 below the surface so for shading only
        public final short[] height = new short[256];
        public final short[] surfaceY = new short[256];
        public final byte[] colorId = new byte[256];
        public final byte[] waterDepth = new byte[256];
    }

    private static final long INDEX_TTL_MS = 1_000;
    private static final int INDEX_BYTES = 8192;
    private static final int REGION_CHUNKS = 1024;

    /** Head of a region file where each chunk is and its last write in seconds */
    private static final class RegionIndex {
        final long readAt = System.currentTimeMillis();
        final int[] locations = new int[REGION_CHUNKS];
        final int[] writes = new int[REGION_CHUNKS];
    }

    private static final Map<Path, RegionIndex> INDEXES = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Path, RegionIndex> eldest) {
            return size() > 64;
        }
    };
    private static final Map<String, Integer> BROKEN = new LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > 8192;
        }
    };

    private MapRegionReader() {
    }

    public static void clear() {
        synchronized (INDEXES) {
            INDEXES.clear();
        }
        synchronized (BROKEN) {
            BROKEN.clear();
        }
    }

    public static int slot(int cx, int cz) {
        return (cx & 31) + (cz & 31) * 32;
    }

    // the cache's own array so never change it
    public static int[] writes(Path regionDir, int rx, int rz) {
        return index(regionDir.resolve("r." + rx + "." + rz + ".mca")).writes;
    }

    private static RegionIndex index(Path file) {
        synchronized (INDEXES) {
            RegionIndex known = INDEXES.get(file);
            if (known != null && System.currentTimeMillis() - known.readAt < INDEX_TTL_MS) {
                return known;
            }
        }
        RegionIndex index = new RegionIndex();
        if (Files.isRegularFile(file)) {
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                if (raf.length() >= INDEX_BYTES) {
                    byte[] head = new byte[INDEX_BYTES];
                    raf.readFully(head);
                    IntBuffer ints = ByteBuffer.wrap(head).asIntBuffer();
                    ints.get(index.locations);
                    ints.get(index.writes);
                }
            } catch (Exception ignored) {
            }
        }
        synchronized (INDEXES) {
            INDEXES.put(file, index);
        }
        return index;
    }

    public static Columns get(Path regionDir, int cx, int cz) {
        Path file = regionDir.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        RegionIndex index = index(file);
        int slot = slot(cx, cz);
        if (index.locations[slot] == 0) {
            return null;
        }
        int written = index.writes[slot];
        String key = file + ":" + slot;
        synchronized (BROKEN) {
            Integer failed = BROKEN.get(key);
            if (failed != null && failed == written) {
                return null;
            }
        }
        Columns columns = null;
        try {
            columns = read(file, cx, cz);
        } catch (Throwable ignored) {
        }
        if (columns == null) {
            synchronized (BROKEN) {
                BROKEN.put(key, written);
            }
        }
        return columns;
    }

    private static Columns read(Path file, int cx, int cz) throws Exception {
        byte[] chunkData;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            int headerIndex = slot(cx, cz) * 4;
            if (raf.length() < 4096) {
                return null;
            }
            raf.seek(headerIndex);
            int loc = raf.readInt();
            int sectorOffset = loc >>> 8;
            int sectorCount = loc & 0xFF;
            if (sectorOffset == 0 || sectorCount == 0) {
                return null;
            }
            raf.seek((long) sectorOffset * 4096);
            int length = raf.readInt();
            int compression = raf.readByte() & 0xFF;
            if (length <= 1 || length > sectorCount * 4096) {
                return null;
            }
            byte[] compressed = new byte[length - 1];
            raf.readFully(compressed);
            chunkData = decompress(compressed, compression);
        }
        CompoundTag root = NbtIo.read(
                new DataInputStream(new ByteArrayInputStream(chunkData)), NbtAccounter.unlimitedHeap());
        if (root.contains("Level")) {
            root = root.getCompound("Level");
        }
        if (!root.contains("Heightmaps")) {
            return null;
        }
        CompoundTag heightmaps = root.getCompound("Heightmaps");
        if (!heightmaps.contains("WORLD_SURFACE")) {
            return null;
        }
        long[] packedHeights = heightmaps.getLongArray("WORLD_SURFACE");
        int minSectionY = root.contains("yPos") ? root.getInt("yPos") : -4;
        int minBlockY = minSectionY * 16;
        int[] surface = unpackHeightmap(packedHeights, minBlockY);
        if (surface == null) {
            return null;
        }
        // a torn read is rejected since terrain avoidance trusts these heights
        for (int height : surface) {
            if (height < minBlockY - 1 || height > 2048) {
                return null;
            }
        }

        Map<Integer, Section> sections = new java.util.HashMap<>();
        for (Tag tag : root.getList("sections", Tag.TAG_COMPOUND)) {
            CompoundTag sectionTag = (CompoundTag) tag;
            if (!sectionTag.contains("block_states")) {
                continue;
            }
            CompoundTag blockStates = sectionTag.getCompound("block_states");
            ListTag paletteTag = blockStates.getList("palette", Tag.TAG_COMPOUND);
            Section section = new Section();
            section.palette = new BlockState[Math.max(1, paletteTag.size())];
            section.water = new boolean[section.palette.length];
            for (int i = 0; i < paletteTag.size(); i++) {
                CompoundTag entry = paletteTag.getCompound(i);
                Block block = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                        .get(ResourceLocation.parse(entry.getString("Name")));
                section.palette[i] = block.defaultBlockState();
                section.water[i] = block == Blocks.WATER
                        || (entry.contains("Properties")
                                && "true".equals(entry.getCompound("Properties").getString("waterlogged")));
            }
            section.data = blockStates.contains("data") ? blockStates.getLongArray("data") : null;
            sections.put((int) sectionTag.getByte("Y"), section);
        }

        Columns columns = new Columns();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int idx = 0; idx < 256; idx++) {
            int y = surface[idx];
            columns.surfaceY[idx] = (short) y;             // before the colour walk moves y down
            int color = 0;
            int water = 0;
            for (int drop = 0; drop < 24 && y >= minBlockY; drop++, y--) {
                BlockState state = stateAt(sections, idx & 15, y, idx >> 4);
                if (state == null || state.isAir()) {
                    continue;
                }
                if (isWater(sections, idx & 15, y, idx >> 4)) {
                    if (water == 0) {
                        int floor = y;
                        while (floor > minBlockY && water < 12
                                && isWater(sections, idx & 15, floor - 1, idx >> 4)) {
                            floor--;
                            water++;
                        }
                    }
                    color = MapColor.WATER.id;
                    break;
                }
                MapColor mapColor = state.getMapColor(EmptyBlockGetter.INSTANCE, cursor.set(idx & 15, y, idx >> 4));
                if (mapColor != MapColor.NONE) {
                    color = mapColor.id;
                    break;
                }
            }
            columns.height[idx] = (short) y;
            columns.colorId[idx] = (byte) color;
            columns.waterDepth[idx] = (byte) water;
        }
        return columns;
    }

    private static final class Section {
        BlockState[] palette;
        boolean[] water;
        long[] data;
    }

    private static BlockState stateAt(Map<Integer, Section> sections, int x, int y, int z) {
        Section section = sections.get(y >> 4);
        if (section == null) {
            return null;
        }
        return section.palette[paletteIndex(section, x, y, z)];
    }

    private static boolean isWater(Map<Integer, Section> sections, int x, int y, int z) {
        Section section = sections.get(y >> 4);
        if (section == null) {
            return false;
        }
        return section.water[paletteIndex(section, x, y, z)];
    }

    private static int paletteIndex(Section section, int x, int y, int z) {
        if (section.data == null || section.palette.length <= 1) {
            return 0;
        }
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(section.palette.length - 1));
        int entriesPerLong = 64 / bits;
        // odd writes may pack narrower than expected so bits come from the data length
        if ((4095 / entriesPerLong) + 1 != section.data.length) {
            for (int tryBits = 4; tryBits <= 16; tryBits++) {
                if ((4095 / (64 / tryBits)) + 1 == section.data.length) {
                    bits = tryBits;
                    entriesPerLong = 64 / tryBits;
                    break;
                }
            }
        }
        int index = ((y & 15) << 8) | (z << 4) | x;
        long word = section.data[index / entriesPerLong];
        int shift = (index % entriesPerLong) * bits;
        int paletteIdx = (int) ((word >>> shift) & ((1L << bits) - 1));
        return paletteIdx < section.palette.length ? paletteIdx : 0;
    }

    private static int[] unpackHeightmap(long[] packed, int minBlockY) {
        for (int bits = 9; bits <= 11; bits++) {
            int entriesPerLong = 64 / bits;
            if ((255 / entriesPerLong) + 1 == packed.length) {
                int[] result = new int[256];
                long mask = (1L << bits) - 1;
                for (int i = 0; i < 256; i++) {
                    long word = packed[i / entriesPerLong];
                    int shift = (i % entriesPerLong) * bits;
                    result[i] = minBlockY + (int) ((word >>> shift) & mask) - 1;
                }
                return result;
            }
        }
        return null;
    }

    private static byte[] decompress(byte[] data, int compression) throws Exception {
        java.io.InputStream in = switch (compression) {
            case 1 -> new GZIPInputStream(new ByteArrayInputStream(data));
            case 2 -> new InflaterInputStream(new ByteArrayInputStream(data));
            default -> new ByteArrayInputStream(data);
        };
        try (in) {
            return in.readAllBytes();
        }
    }
}
