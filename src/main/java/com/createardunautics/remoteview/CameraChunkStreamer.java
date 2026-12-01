package com.createardunautics.remoteview;

import com.createardunautics.core.CrashGuard;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Vec3i;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Sends the loaded terrain around a remote camera to its viewer out of band
 */
final class CameraChunkStreamer {

    // chunks and the outer ring is border because Sodium wants all eight neighbours
    private static final int ZONE_RADIUS = 8;
    private static final int SEND_BUDGET_PER_TICK = 6;
    // expires by itself once the viewer stops refreshing it
    private static final TicketType<ChunkPos> CAMERA_ZONE_TICKET =
            TicketType.create("createardunautics_camera_zone", Comparator.comparingLong(ChunkPos::toLong), 200);
    private static final int TICKET_REFRESH_TICKS = 100;

    private static final Map<UUID, CameraChunkStreamer> BY_PLAYER = new ConcurrentHashMap<>();

    private final LongSet sent = new LongOpenHashSet();
    private int ticketTick;

    private CameraChunkStreamer() {
    }

    static void tick(ServerPlayer player, double camX, double camZ) {
        BY_PLAYER.computeIfAbsent(player.getUUID(), id -> new CameraChunkStreamer())
                .run(player, camX, camZ);
    }

    static void stop(ServerPlayer player) {
        CameraChunkStreamer streamer = BY_PLAYER.remove(player.getUUID());
        if (streamer == null || streamer.sent.isEmpty()) {
            return;
        }
        try {
            for (long key : streamer.sent.toLongArray()) {
                ChunkPos pos = new ChunkPos(key);
                if (!player.getChunkTrackingView().contains(pos.x, pos.z)) {
                    player.connection.send(new ClientboundForgetLevelChunkPacket(pos));
                }
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
        streamer.sent.clear();
    }

    static void clearAll() {
        BY_PLAYER.clear();
    }

    private void run(ServerPlayer player, double camX, double camZ) {
        if (!(player.level() instanceof ServerLevel level)) {
            return;
        }
        int centreX = net.minecraft.core.SectionPos.blockToSectionCoord(camX);
        int centreZ = net.minecraft.core.SectionPos.blockToSectionCoord(camZ);

        if (ticketTick-- <= 0) {
            ticketTick = TICKET_REFRESH_TICKS;
            holdZone(level, centreX, centreZ);
        }
        forgetChunksOutsideZone(player, centreX, centreZ);
        sendChunksInZone(player, level, centreX, centreZ);
    }

    private void holdZone(ServerLevel level, int centreX, int centreZ) {
        try {
            for (int dx = -ZONE_RADIUS; dx <= ZONE_RADIUS; dx++) {
                for (int dz = -ZONE_RADIUS; dz <= ZONE_RADIUS; dz++) {
                    ChunkPos pos = new ChunkPos(centreX + dx, centreZ + dz);
                    level.getChunkSource().addRegionTicket(CAMERA_ZONE_TICKET, pos, 0, pos);
                }
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
    }

    private void forgetChunksOutsideZone(ServerPlayer player, int centreX, int centreZ) {
        if (sent.isEmpty()) {
            return;
        }
        int keep = ZONE_RADIUS + 2;                        // hysteresis so the edge does not thrash
        var iterator = sent.iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            if (Math.max(Math.abs(x - centreX), Math.abs(z - centreZ)) <= keep) {
                continue;
            }
            iterator.remove();
            // never un-send what vanilla keeps for this player
            if (!player.getChunkTrackingView().contains(x, z)) {
                player.connection.send(new ClientboundForgetLevelChunkPacket(new ChunkPos(x, z)));
            }
        }
    }

    private void sendChunksInZone(ServerPlayer player, ServerLevel level, int centreX, int centreZ) {
        int budget = SEND_BUDGET_PER_TICK;
        for (int ring = 0; ring <= ZONE_RADIUS && budget > 0; ring++) {
            for (int dx = -ring; dx <= ring && budget > 0; dx++) {
                for (int dz = -ring; dz <= ring && budget > 0; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    if (sendOne(player, level, centreX + dx, centreZ + dz)) {
                        budget--;
                    }
                }
            }
        }
    }

    private boolean sendOne(ServerPlayer player, ServerLevel level, int x, int z) {
        long key = ChunkPos.asLong(x, z);
        if (sent.contains(key) || player.getChunkTrackingView().contains(x, z)) {
            return false;
        }
        try {
            // only chunks already loaded and never a synchronous load
            if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) instanceof LevelChunk chunk) {
                player.connection.send(chunk.getAuxLightManager(chunk.getPos()).sendLightDataTo(
                        new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null)));
                sent.add(key);
                return true;
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("camera chunk stream", new Vec3i(x, 0, z), throwable);
        }
        return false;
    }
}
