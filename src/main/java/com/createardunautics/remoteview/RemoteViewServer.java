package com.createardunautics.remoteview;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.core.CrashGuard;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Streams the camera pose every tick to each player watching a remote monitor
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID)
public final class RemoteViewServer {

    private static final double MONITOR_REACH_SQ = 24.0 * 24.0;

    private static final Map<UUID, BlockPos> VIEWERS = new ConcurrentHashMap<>();
    // read by the Sable tracking mixin so ships around the lens reach the viewer
    private static final Map<UUID, Vec3> CAMERA_POS = new ConcurrentHashMap<>();

    private RemoteViewServer() {
    }

    public static void start(ServerPlayer player, BlockPos monitorPos) {
        if (!(player.level().getBlockEntity(monitorPos) instanceof RemoteMonitorBlockEntity monitor)) {
            return;
        }
        if (outOfReach(player, monitorPos)) {
            return;
        }
        if (monitor.getBound() == null) {
            player.displayClientMessage(monitor.statusLine(), true);
            return;
        }
        VIEWERS.put(player.getUUID(), monitorPos.immutable());
        if (!push(player, monitorPos)) {
            stop(player, true);
        }
    }

    public static Vec3 cameraPosition(UUID playerId) {
        return CAMERA_POS.get(playerId);
    }

    public static void stop(ServerPlayer player, boolean notifyClient) {
        VIEWERS.remove(player.getUUID());
        CAMERA_POS.remove(player.getUUID());
        AUTOPILOTS.remove(player.getUUID());
        CameraChunkStreamer.stop(player);
        if (notifyClient) {
            PacketDistributor.sendToPlayer(player, RemoteViewNetworking.ViewFeedPayload.ended());
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (VIEWERS.isEmpty()) {
            return;
        }
        try {
            for (Map.Entry<UUID, BlockPos> entry : VIEWERS.entrySet()) {
                ServerPlayer player = event.getServer().getPlayerList().getPlayer(entry.getKey());
                if (player == null) {
                    VIEWERS.remove(entry.getKey());
                    continue;
                }
                if (!push(player, entry.getValue())) {
                    stop(player, true);
                }
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("remote camera feed", "-", throwable);
            VIEWERS.clear();
        }
    }

    private static boolean push(ServerPlayer player, BlockPos monitorPos) {
        if (outOfReach(player, monitorPos)
                || !(player.level().getBlockEntity(monitorPos) instanceof RemoteMonitorBlockEntity monitor)) {
            return false;
        }
        RemoteCameraBlockEntity camera = monitor.camera();
        if (camera == null) {
            return false;
        }
        double[] pose = camera.worldEyeAndLook();
        if (pose == null) {
            return false;
        }
        float pitch = (float) -Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, pose[4]))));
        float yaw = (float) -Math.toDegrees(Math.atan2(pose[3], pose[5]));
        RemoteCameraBlockEntity.Anchor plot = camera.plotAnchor();
        RemoteViewNetworking.Anchor anchor = plot == null ? null : new RemoteViewNetworking.Anchor(plot.craft(),
                plot.eye().x, plot.eye().y, plot.eye().z, plot.look().x, plot.look().y, plot.look().z);
        PacketDistributor.sendToPlayer(player, new RemoteViewNetworking.ViewFeedPayload(
                true, player.level().getGameTime(), pose[0], pose[1], pose[2], yaw, pitch, "",
                anchor, horizon(player, plot)));
        CAMERA_POS.put(player.getUUID(), new Vec3(pose[0], pose[1], pose[2]));
        CameraChunkStreamer.tick(player, pose[0], pose[2]);
        return true;
    }

    /** Autopilot flying the camera's craft per viewer looked up again every second */
    private record AutopilotLink(java.util.UUID craft, com.createardunautics.autopilot.Autopilot2BlockEntity autopilot,
                                 long until) {
    }

    private static final Map<UUID, AutopilotLink> AUTOPILOTS = new ConcurrentHashMap<>();

    private static RemoteViewNetworking.Horizon horizon(ServerPlayer player, RemoteCameraBlockEntity.Anchor plot) {
        try {
            return lookUpHorizon(player, plot);
        } catch (Throwable throwable) {
            // the horizon is an extra and must never take the picture down with it
            CrashGuard.rethrowIfFatal(throwable);
            return null;
        }
    }

    private static RemoteViewNetworking.Horizon lookUpHorizon(ServerPlayer player, RemoteCameraBlockEntity.Anchor plot) {
        if (plot == null) {
            AUTOPILOTS.remove(player.getUUID());
            return null;
        }
        long now = player.level().getGameTime();
        AutopilotLink link = AUTOPILOTS.get(player.getUUID());
        if (link == null || !link.craft().equals(plot.craft()) || now >= link.until()
                || (link.autopilot() != null && link.autopilot().isRemoved())) {
            link = new AutopilotLink(plot.craft(),
                    com.createardunautics.autopilot.AutopilotRegistry.onCraft(plot.craft()), now + 20);
            AUTOPILOTS.put(player.getUUID(), link);
        }
        com.createardunautics.autopilot.Autopilot2BlockEntity ap = link.autopilot();
        if (ap == null) {
            return null;
        }
        double[] attitude = ap.attitude();
        return new RemoteViewNetworking.Horizon(plot.craft(), ap.nose().get3DDataValue(), attitude != null,
                attitude != null ? (float) attitude[0] : 0.0F, attitude != null ? (float) attitude[1] : 0.0F);
    }

    private static boolean outOfReach(ServerPlayer player, BlockPos monitorPos) {
        try {
            Vec3 world = com.createardunautics.core.SableSpace.toWorld(
                    player.level(), Vec3.atCenterOf(monitorPos));
            return player.position().distanceToSqr(world) > MONITOR_REACH_SQ;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        VIEWERS.remove(event.getEntity().getUUID());
        CAMERA_POS.remove(event.getEntity().getUUID());
        AUTOPILOTS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        VIEWERS.clear();
        CAMERA_POS.clear();
        AUTOPILOTS.clear();
        CameraChunkStreamer.clearAll();
        RemoteCameraRegistry.clearAll();
    }
}
