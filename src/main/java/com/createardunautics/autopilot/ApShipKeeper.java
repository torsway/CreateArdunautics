package com.createardunautics.autopilot;

import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Keeps an autopiloted ship and the land ahead of it loaded with no player around
 */
public final class ApShipKeeper {

    public static final SubLevelLoadingTicketType<UUID> AUTOPILOT_TICKET = SubLevelLoadingTicketType.create(
            ResourceLocation.fromNamespaceAndPath("createardunautics", "autopilot"), UUIDUtil.CODEC);

    // world chunks ahead of the flight and expires after 5 s
    private static final TicketType<ChunkPos> LOOKAHEAD_TICKET =
            TicketType.create("createardunautics_ap_lookahead", Comparator.comparingLong(ChunkPos::toLong), 100);

    private ApShipKeeper() {
    }

    // Forces the static ticket registration early so saved tickets load by name
    public static void init() {
    }

    public static void holdShip(ServerLevel level, ServerSubLevel ship, UUID apId) {
        try {
            if (SubLevelContainer.getContainer(level) instanceof ServerSubLevelContainer container) {
                container.addForceLoadTicket(ship, AUTOPILOT_TICKET, apId);
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("autopilot ship force-load", "-", t);
        }
    }

    public static void releaseShip(ServerLevel level, ServerSubLevel ship, UUID apId) {
        try {
            if (SubLevelContainer.getContainer(level) instanceof ServerSubLevelContainer container) {
                container.removeForceLoadTicket(ship, AUTOPILOT_TICKET, apId);
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
        }
    }

    public static void loadAhead(ServerLevel level, double x, double z) {
        try {
            ChunkPos pos = new ChunkPos((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
            level.getChunkSource().addRegionTicket(LOOKAHEAD_TICKET, pos, 2, pos);
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
        }
    }
}
