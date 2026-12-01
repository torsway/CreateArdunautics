package com.createardunautics.remoteview.client;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.autopilot.client.FlightOverlay;
import com.createardunautics.autopilot.client.TerminalControl;
import com.mojang.blaze3d.platform.InputConstants;
import com.createardunautics.core.Lang;
import com.createardunautics.core.CrashGuard;
import com.createardunautics.remoteview.RemoteViewNetworking;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Remote monitor client that places the eye every frame and leaves ESC to the terminal
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID, value = Dist.CLIENT)
public final class RemoteViewClient {

    private static final int FEED_TIMEOUT_TICKS = 60;
    // chunks and about 13 MB of slots
    private static final int MAX_STORAGE_RADIUS = 640;
    // ticks behind the newest pose so arrival jitter evens out
    private static final double PLAYBACK_DELAY = 1.5;
    private static final int BUFFER = 16;
    private static final int LATE_FRAME_TICKS = 20;

    private static RemoteViewCameraEntity camera;
    private static int sinceFeed;
    private static boolean shiftPrev;
    // null until first asked because ModList is not ready when this class loads
    private static Boolean distantHorizons;
    private static int originalChunkRadius = -1;
    private static int appliedChunkRadius = -1;

    @Nullable
    private static RemoteViewNetworking.Anchor anchor;
    @Nullable
    private static RemoteViewNetworking.Horizon horizon;

    private static final long[] bufTick = new long[BUFFER];
    private static final double[] bufX = new double[BUFFER];
    private static final double[] bufY = new double[BUFFER];
    private static final double[] bufZ = new double[BUFFER];
    private static final float[] bufYaw = new float[BUFFER];
    private static final float[] bufPitch = new float[BUFFER];
    private static int bufCount;
    private static int bufHead;
    // the server does not answer a leave so frames sent before it heard keep coming
    private static long lateFramesUntil = Long.MIN_VALUE;
    private static double lagTicks = Double.NaN;

    private static double viewFov = 70.0;
    private static double fallbackRoll;
    private static double fallbackPitch;
    private static boolean horizonDrawn;
    private static boolean broken;

    private RemoteViewClient() {
    }

    public static boolean isActive() {
        return camera != null;
    }

    public static boolean isRemoteCamera(@Nullable net.minecraft.world.entity.Entity entity) {
        return entity != null && entity == camera;
    }

    public static void acceptFeed(RemoteViewNetworking.ViewFeedPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (!payload.active()) {
            exit(Lang.tr("status.no_connection"));
            return;
        }
        if (mc.level == null || mc.player == null || camera == null && payload.tick() < lateFramesUntil) {
            return;
        }
        try {
            if (camera == null) {
                camera = new RemoteViewCameraEntity(CreateArdunautics.REMOTE_VIEW_CAMERA.get(), mc.level);
                camera.snapPose(payload.x(), payload.y(), payload.z(), payload.yaw(), payload.pitch());
                mc.setCameraEntity(camera);
                closeInLods(true);
                shiftPrev = true;                          // ignore a shift that is still held
                bufCount = 0;
                bufHead = 0;
                lagTicks = Double.NaN;
                mc.player.displayClientMessage(Lang.tr("hud.camera.exit_hint"), true);
            }
            anchor = payload.anchor();
            horizon = payload.horizon();
            bufferPose(mc, payload);
            if (broken) {
                camera.pushPose(payload.x(), payload.y(), payload.z(), payload.yaw(), payload.pitch());
            }
            widenChunkStorage(mc, payload.x(), payload.z());
            sinceFeed = 0;
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("remote camera view", "-", throwable);
            exit(null);
        }
    }

    public static void exit(Component reason) {
        if (camera == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (bufCount > 0) {
            lateFramesUntil = bufTick[Math.floorMod(bufHead - 1, BUFFER)] + LATE_FRAME_TICKS;
        }
        camera = null;
        sinceFeed = 0;
        anchor = null;
        horizon = null;
        bufCount = 0;
        horizonDrawn = false;
        closeInLods(false);
        restoreChunkStorage(mc);
        try {
            if (mc.player != null) {
                mc.setCameraEntity(mc.player);
                if (reason != null) {
                    mc.player.displayClientMessage(reason, true);
                }
            } else {
                mc.setCameraEntity(null);
            }
            // the server ends the feed by player so this position is not read
            PacketDistributor.sendToServer(
                    new RemoteViewNetworking.ViewRequestPayload(BlockPos.ZERO, false));
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
    }

    private static void bufferPose(Minecraft mc, RemoteViewNetworking.ViewFeedPayload p) {
        if (bufCount > 0) {
            int newest = Math.floorMod(bufHead - 1, BUFFER);
            if (p.tick() <= bufTick[newest]) {
                return;
            }
        }
        bufTick[bufHead] = p.tick();
        bufX[bufHead] = p.x();
        bufY[bufHead] = p.y();
        bufZ[bufHead] = p.z();
        bufYaw[bufHead] = p.yaw();
        bufPitch[bufHead] = p.pitch();
        bufHead = (bufHead + 1) % BUFFER;
        bufCount = Math.min(bufCount + 1, BUFFER);
        double lag = mc.level.getGameTime() - p.tick();
        // a jump this size is a server clock correction not jitter so re-anchor
        lagTicks = Double.isNaN(lagTicks) || Math.abs(lag - lagTicks) > 20.0 ? lag : lagTicks + 0.1 * (lag - lagTicks);
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Pre event) {
        if (camera == null || broken) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.level == null || mc.getCameraEntity() != camera) {
                return;
            }
            float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            if (!poseFromCraft(mc, partialTick)) {
                poseFromBuffer(mc, partialTick);
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            broken = true;                                 // fall back to the packet-by-packet view
            CrashGuard.report("remote camera frame pose", "-", throwable);
        }
    }

    @Nullable
    private static ClientSubLevel craft(Minecraft mc, UUID id) {
        var container = SubLevelContainer.getContainer(mc.level);
        if (container == null || id == null) {
            return null;
        }
        return container.getSubLevel(id) instanceof ClientSubLevel ship && !ship.isRemoved() ? ship : null;
    }

    // from the craft's render pose so the eye sits exactly where the craft is drawn
    private static boolean poseFromCraft(Minecraft mc, float partialTick) {
        RemoteViewNetworking.Anchor a = anchor;
        if (a == null) {
            return false;
        }
        ClientSubLevel ship = craft(mc, a.craft());
        if (ship == null) {
            return false;
        }
        Pose3dc pose = ship.renderPose(partialTick);
        Vec3 eye = pose.transformPosition(new Vec3(a.eyeX(), a.eyeY(), a.eyeZ()));
        Vec3 look = pose.transformNormal(new Vec3(a.lookX(), a.lookY(), a.lookZ()));
        if (!finite(eye) || !finite(look) || look.lengthSqr() < 1.0E-8) {
            return false;
        }
        look = look.normalize();
        float pitch = (float) -Math.toDegrees(Math.asin(Mth.clamp(look.y, -1.0, 1.0)));
        float yaw = (float) -Math.toDegrees(Math.atan2(look.x, look.z));
        camera.framePose(eye.x, eye.y, eye.z, yaw, pitch);
        return true;
    }

    private static void poseFromBuffer(Minecraft mc, float partialTick) {
        if (bufCount == 0 || Double.isNaN(lagTicks)) {
            return;
        }
        double t = mc.level.getGameTime() + partialTick - lagTicks - PLAYBACK_DELAY;
        int oldest = Math.floorMod(bufHead - bufCount, BUFFER);
        int newest = Math.floorMod(bufHead - 1, BUFFER);
        int a;
        int b;
        double f;
        if (bufCount == 1 || t <= bufTick[oldest]) {
            a = b = t <= bufTick[oldest] ? oldest : newest;
            f = 0.0;
        } else if (t >= bufTick[newest]) {
            // past the newest so carry on along the last step for a moment rather than freeze
            a = Math.floorMod(newest - 1, BUFFER);
            b = newest;
            double span = Math.max(1.0, bufTick[b] - bufTick[a]);
            f = 1.0 + Math.min(t - bufTick[newest], 2.0) / span;
        } else {
            a = oldest;
            b = oldest;
            for (int i = 0; i < bufCount - 1; i++) {
                int i0 = (oldest + i) % BUFFER;
                int i1 = (oldest + i + 1) % BUFFER;
                if (t >= bufTick[i0] && t < bufTick[i1]) {
                    a = i0;
                    b = i1;
                    break;
                }
            }
            double span = Math.max(1.0, bufTick[b] - bufTick[a]);
            f = a == b ? 0.0 : (t - bufTick[a]) / span;
        }
        double x = bufX[a] + (bufX[b] - bufX[a]) * f;
        double y = bufY[a] + (bufY[b] - bufY[a]) * f;
        double z = bufZ[a] + (bufZ[b] - bufZ[a]) * f;
        float yaw = (float) (bufYaw[a] + Mth.wrapDegrees(bufYaw[b] - bufYaw[a]) * f);
        float pitch = (float) (bufPitch[a] + (bufPitch[b] - bufPitch[a]) * f);
        camera.framePose(x, y, z, yaw, pitch);
    }

    private static boolean finite(Vec3 v) {
        return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }

    // Grows only the radius because moving the ring buffer's centre would alias chunks
    private static void widenChunkStorage(Minecraft mc, double camX, double camZ) {
        if (mc.level == null || mc.player == null) {
            return;
        }
        try {
            int camChunkX = net.minecraft.core.SectionPos.blockToSectionCoord(camX);
            int camChunkZ = net.minecraft.core.SectionPos.blockToSectionCoord(camZ);
            int away = Math.max(Math.abs(camChunkX - mc.player.chunkPosition().x),
                    Math.abs(camChunkZ - mc.player.chunkPosition().z));
            int needed = away + mc.options.getEffectiveRenderDistance() + 2;
            if (needed > MAX_STORAGE_RADIUS) {
                needed = MAX_STORAGE_RADIUS;
            }
            if (originalChunkRadius < 0) {
                originalChunkRadius = serverViewDistance(mc);
            }
            int current = appliedChunkRadius > 0
                    ? appliedChunkRadius : Math.max(2, originalChunkRadius) + 3;
            if (needed > current) {
                mc.level.getChunkSource().updateViewRadius(needed - 3);  // the store's radius is arg plus 3 with arg at least 2
                appliedChunkRadius = needed;
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
    }

    private static void restoreChunkStorage(Minecraft mc) {
        int restore = originalChunkRadius;
        originalChunkRadius = -1;
        appliedChunkRadius = -1;
        if (restore < 0 || mc.level == null) {
            return;
        }
        try {
            mc.level.getChunkSource().updateViewRadius(restore);
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
    }

    private static int serverViewDistance(Minecraft mc) {
        try {
            int server = ((com.createardunautics.mixin.OptionsServerViewAccessor) (Object) mc.options)
                    .createardunautics$getServerRenderDistance();
            if (server > 0) {
                return server;
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
        return mc.options.getEffectiveRenderDistance();
    }

    private static void closeInLods(boolean entering) {
        if (distantHorizons == null) {
            distantHorizons = net.neoforged.fml.ModList.get() != null
                    && net.neoforged.fml.ModList.get().isLoaded("distanthorizons");
        }
        if (!distantHorizons) {
            return;
        }
        try {
            if (entering) {
                RemoteViewDhCompat.enter();
            } else {
                RemoteViewDhCompat.leave();
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            distantHorizons = false;
        }
    }

    @SubscribeEvent
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        if (camera == null) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                camera = null;
                return;
            }
            if (mc.getCameraEntity() != camera) {
                exit(null);
                return;
            }
            if (++sinceFeed > FEED_TIMEOUT_TICKS) {
                exit(Lang.tr("status.no_connection"));
                return;
            }
            long window = mc.getWindow().getWindow();
            boolean shift = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)
                    || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
            if (shift && !shiftPrev) {
                shiftPrev = true;
                exit(null);
                return;
            }
            shiftPrev = shift;
            // the terminal reads raw GLFW so it keeps its WASD
            keepBodyStill(mc.options);
            RemoteViewNetworking.Horizon h = horizon;
            if (h != null && h.live()) {
                fallbackRoll += Mth.wrapDegrees(Math.toDegrees(h.roll() - fallbackRoll)) * (Math.PI / 180.0) * 0.5;
                fallbackPitch += (h.pitch() - fallbackPitch) * 0.5;
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("remote camera view tick", "-", throwable);
            exit(null);
        }
    }

    private static void keepBodyStill(Options options) {
        options.keyUp.setDown(false);
        options.keyDown.setDown(false);
        options.keyLeft.setDown(false);
        options.keyRight.setDown(false);
        options.keyJump.setDown(false);
        options.keySprint.setDown(false);
        options.keyAttack.setDown(false);
        options.keyUse.setDown(false);
        options.keyPickItem.setDown(false);
    }

    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (camera == null) {
            return;
        }
        event.getInput().leftImpulse = 0.0F;
        event.getInput().forwardImpulse = 0.0F;
        event.getInput().up = false;
        event.getInput().down = false;
        event.getInput().left = false;
        event.getInput().right = false;
        event.getInput().jumping = false;
    }

    @SubscribeEvent
    public static void onRenderHand(net.neoforged.neoforge.client.event.RenderHandEvent event) {
        if (camera != null) {
            event.setCanceled(true);
        }
    }

    // picking runs from the camera entity so a click would act where the camera points
    @SubscribeEvent
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (camera != null) {
            event.setSwingHand(false);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        if (camera != null && event.usedConfiguredFov() && Minecraft.getInstance().getCameraEntity() == camera) {
            viewFov = event.getFOV();
        }
    }

    @SubscribeEvent
    public static void onRenderGuiLayer(RenderGuiLayerEvent.Pre event) {
        if (camera != null && (horizonDrawn || TerminalControl.isHudHidden())
                && VanillaGuiLayers.CROSSHAIR.equals(event.getName())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onRenderGuiPost(RenderGuiEvent.Post event) {
        if (camera == null) {
            return;
        }
        try {
            horizonDrawn = drawHorizon(event.getGuiGraphics(), Minecraft.getInstance(),
                    event.getPartialTick().getGameTimeDeltaPartialTick(false));
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("remote camera HUD", "-", throwable);
            exit(null);
        }
    }

    // roll and pitch in radians from the render pose so the horizon moves with the picture
    @Nullable
    private static double[] attitude(Minecraft mc, RemoteViewNetworking.Horizon h, float partialTick) {
        ClientSubLevel ship = craft(mc, h.craft());
        if (ship != null) {
            Direction nose = Direction.from3DDataValue(h.nose());
            Pose3dc pose = ship.renderPose(partialTick);
            Vec3 f = pose.transformNormal(new Vec3(nose.getStepX(), nose.getStepY(), nose.getStepZ()));
            Vec3 u = pose.transformNormal(new Vec3(0.0, 1.0, 0.0));
            if (finite(f) && finite(u) && f.lengthSqr() > 1.0E-8 && u.lengthSqr() > 1.0E-8) {
                f = f.normalize();
                u = u.normalize();
                double rightY = f.z * u.x - f.x * u.z;
                return new double[] {Math.atan2(-rightY, u.y), Math.asin(Mth.clamp(f.y, -1.0, 1.0))};
            }
        }
        return h.live() ? new double[] {fallbackRoll, fallbackPitch} : null;
    }

    private static boolean drawHorizon(GuiGraphics g, Minecraft mc, float partialTick) {
        RemoteViewNetworking.Horizon h = horizon;
        if (h == null || mc.options.hideGui || mc.screen != null || TerminalControl.isHudHidden()) {
            return false;
        }
        double[] att = attitude(mc, h, partialTick);
        if (att == null) {
            return false;
        }
        FlightOverlay.monitor(g, att[0], Math.toDegrees(att[1]), viewFov);
        return true;
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        camera = null;
        lateFramesUntil = Long.MIN_VALUE;
        sinceFeed = 0;
        anchor = null;
        horizon = null;
        bufCount = 0;
        horizonDrawn = false;
    }
}
