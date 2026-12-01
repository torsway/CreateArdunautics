package com.createardunautics.autopilot;

import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Names a world for the clients' map caches since server folders are nearly all called world
 */
public final class MapWorldId extends SavedData {

    private static final String FILE = "createardunautics_map";

    private final UUID id;

    private MapWorldId(UUID id) {
        this.id = id;
    }

    // server thread only
    public static UUID of(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(MapWorldId::create, MapWorldId::load), FILE).id;
    }

    private static MapWorldId create() {
        MapWorldId created = new MapWorldId(UUID.randomUUID());
        created.setDirty();
        return created;
    }

    private static MapWorldId load(CompoundTag tag, HolderLookup.Provider registries) {
        return new MapWorldId(tag.getUUID("Id"));
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putUUID("Id", id);
        return tag;
    }
}
