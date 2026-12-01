package com.createardunautics.autopilot.client;

import com.createardunautics.CreateArdunautics;
import com.mojang.blaze3d.platform.InputConstants;
import com.createardunautics.autopilot.Autopilot2Networking;
import com.createardunautics.autopilot.flight.ApMode;
import com.createardunautics.core.Lang;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Flying from a terminal with the keyboard taken over and the mouse left free
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID, value = Dist.CLIENT)
public final class TerminalControl {

    private static final int LINK_TIMEOUT_TICKS = 60;
    private static final int[] NO_KEYS = new int[0];
    private static final TerminalBinding[] BINDINGS = TerminalBinding.values();

    private static boolean active;
    private static BlockPos pos;
    private static ApMode mode = ApMode.OFF;
    private static Component status = Component.empty();
    private static double speed, alt, heading;
    private static double shownSpeed, shownAlt, shownHeading;
    private static double lastSpeed, lastAlt, lastHeading;
    private static boolean hasShip, linked;

    private static int sinceTelemetry;
    private static final boolean[] PREV = new boolean[BINDINGS.length];
    private static boolean hudHidden;
    private static int[] watched = NO_KEYS;
    private static boolean escapeHeld;

    private TerminalControl() {
    }

    public static boolean isActive() {
        return active;
    }

    public static boolean isHudHidden() {
        return active && hudHidden;
    }

    public static boolean isFlying(BlockPos terminal) {
        return active && terminal.equals(pos);
    }

    public static void start(Autopilot2Networking.TerminalUiPayload payload) {
        if (active && payload.pos().equals(pos)) {
            accept(payload);                               // right click held on the terminal it already flies
            return;
        }
        active = true;
        pos = payload.pos();
        sinceTelemetry = 0;
        hudHidden = false;
        escapeHeld = false;
        java.util.Arrays.fill(PREV, false);
        TerminalRenderer.resetKeys();
        accept(payload);
        shownSpeed = lastSpeed = speed;
        shownAlt = lastAlt = alt;
        shownHeading = lastHeading = heading;
    }

    public static void accept(Autopilot2Networking.TerminalUiPayload payload) {
        if (!active || pos == null || !pos.equals(payload.pos())) {
            return;
        }
        linked = payload.linked();
        mode = ApMode.byOrdinal(payload.mode());
        status = payload.status();
        hasShip = payload.hasShip();
        watched = payload.keys();
        sinceTelemetry = 0;
        if (linked) {
            speed = payload.speed();
            alt = payload.alt();
            heading = payload.heading();
        }
    }

    public static void stop(Component reason) {
        if (!active) {
            return;
        }
        active = false;
        if (pos != null) {
            PacketDistributor.sendToServer(new Autopilot2Networking.TerminalInputPayload(pos, 0, 0, 0,
                    Autopilot2Networking.TerminalInputPayload.ACTION_NONE, NO_KEYS));
        }
        pos = null;
        Minecraft mc = Minecraft.getInstance();
        if (reason != null && mc.player != null) {
            mc.player.displayClientMessage(reason, true);
        }
    }

    // every handler here lets the keyboard go on any error so the player is never stuck
    @SubscribeEvent
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        if (!active) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                active = false;
                pos = null;
                return;
            }
            if (++sinceTelemetry > LINK_TIMEOUT_TICKS) {
                stop(Lang.tr("status.no_connection"));
                return;
            }
            lastSpeed = shownSpeed;
            lastAlt = shownAlt;
            lastHeading = shownHeading;
            shownSpeed += (speed - shownSpeed) * 0.5;
            shownAlt += (alt - shownAlt) * 0.5;
            shownHeading += Mth.wrapDegrees(heading - shownHeading) * 0.5;
            boolean escape = down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE);
            if (mc.screen != null) {
                // only the autopilot's own windows get this far so the sticks rest and the link stays up
                escapeHeld = escape;
                TerminalRenderer.tick(0);
                sendInput(0, 0, 0, Autopilot2Networking.TerminalInputPayload.ACTION_NONE, NO_KEYS);
                return;
            }
            // ESC read straight from GLFW so it gives the keyboard back whatever else breaks
            if (escape && !escapeHeld) {
                stop(null);
                return;
            }
            escapeHeld = escape;
            // Pre because vanilla takes hotbar and inventory clicks during Minecraft.tick()
            swallowVanillaKeys(mc.options);
            poll(mc);
        } catch (Throwable throwable) {
            com.createardunautics.core.CrashGuard.rethrowIfFatal(throwable);
            com.createardunautics.core.CrashGuard.report("autopilot terminal control", "-", throwable);
            active = false;
            pos = null;
        }
    }

    private static void swallowVanillaKeys(Options options) {
        options.keyUp.setDown(false);
        options.keyDown.setDown(false);
        options.keyLeft.setDown(false);
        options.keyRight.setDown(false);
        options.keyJump.setDown(false);
        options.keySprint.setDown(false);
        options.keyShift.setDown(false);
        options.keyDrop.setDown(false);
        options.keySwapOffhand.setDown(false);
        options.keyInventory.setDown(false);
        // clicks are queued so they are drained or they fire later
        drain(options.keyJump);
        drain(options.keyDrop);
        drain(options.keySwapOffhand);
        drain(options.keyInventory);
        for (net.minecraft.client.KeyMapping slot : options.keyHotbarSlots) {
            slot.setDown(false);
            drain(slot);
        }
        for (net.minecraft.client.KeyMapping mapping : options.keyMappings) {
            for (int key : watched) {
                claim(mapping, key);
            }
            for (TerminalBinding binding : BINDINGS) {
                claim(mapping, binding.key());
            }
        }
    }

    private static void claim(net.minecraft.client.KeyMapping mapping, int key) {
        if (mapping.matches(key, GLFW.glfwGetKeyScancode(key))) {
            mapping.setDown(false);
            drain(mapping);
        }
    }

    private static void drain(net.minecraft.client.KeyMapping mapping) {
        while (mapping.consumeClick()) {
        }
    }

    private static void poll(Minecraft mc) {
        long window = mc.getWindow().getWindow();
        int climb = axis(window, TerminalBinding.PITCH_UP, TerminalBinding.PITCH_DOWN);
        int turn = axis(window, TerminalBinding.ROLL_RIGHT, TerminalBinding.ROLL_LEFT);
        int throttle = axis(window, TerminalBinding.THROTTLE_UP, TerminalBinding.THROTTLE_DOWN);

        int action = Autopilot2Networking.TerminalInputPayload.ACTION_NONE;
        int held = 0;
        for (TerminalBinding binding : BINDINGS) {
            boolean pressed = down(window, binding.key());
            boolean press = pressed && !PREV[binding.ordinal()];
            PREV[binding.ordinal()] = pressed;
            if (pressed && binding.modelKey >= 0) {
                held |= 1 << binding.modelKey;
            }
            if (!press) {
                continue;
            }
            if (binding.mode != null) {
                action = Autopilot2Networking.TerminalInputPayload.modeAction(binding.mode);
            } else if (binding == TerminalBinding.DROP) {
                action = Autopilot2Networking.TerminalInputPayload.ACTION_DROP;
            } else if (binding == TerminalBinding.WINDOW) {
                action = Autopilot2Networking.TerminalInputPayload.ACTION_WINDOW;
            } else if (binding == TerminalBinding.HUD) {
                hudHidden = !hudHidden;
            }
        }
        TerminalRenderer.tick(held);
        sendInput(climb, turn, throttle, action,
                java.util.Arrays.stream(watched).filter(key -> down(window, key)).toArray());
    }

    private static int axis(long window, TerminalBinding plus, TerminalBinding minus) {
        return (down(window, plus.key()) ? 1 : 0) - (down(window, minus.key()) ? 1 : 0);
    }

    // every tick because the answers keep the link and the tapes alive
    private static void sendInput(int climb, int turn, int throttle, int action, int[] keys) {
        PacketDistributor.sendToServer(new Autopilot2Networking.TerminalInputPayload(pos, climb, turn, throttle,
                action, keys));
    }

    private static boolean down(long window, int key) {
        return InputConstants.isKeyDown(window, key);
    }

    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (!active) {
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

    // ESC only shows as the pause screen and cancelling other screens could strand the player
    @SubscribeEvent(receiveCanceled = true)
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!active || event.getNewScreen() == null) {
            return;
        }
        try {
            Screen screen = event.getNewScreen();
            if (screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
                event.setCanceled(true);
                if (!escapeHeld) {
                    stop(null);
                }
            } else if (!(screen instanceof Autopilot2Screen || screen instanceof VehicleScreen)) {
                stop(null);
            }
        } catch (Throwable throwable) {
            com.createardunautics.core.CrashGuard.rethrowIfFatal(throwable);
            active = false;
            pos = null;
        }
    }

    // the key that closed a window is still down next tick and was not for the terminal
    @SubscribeEvent
    public static void onScreenClosing(ScreenEvent.Closing event) {
        escapeHeld = true;
    }

    @SubscribeEvent
    public static void onRenderGui(RenderGuiEvent.Post event) {
        if (!active || hudHidden || Minecraft.getInstance().screen != null) {
            return;
        }
        try {
            drawHud(event.getGuiGraphics(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
        } catch (Throwable throwable) {
            com.createardunautics.core.CrashGuard.rethrowIfFatal(throwable);
            com.createardunautics.core.CrashGuard.report("autopilot terminal HUD", "-", throwable);
            active = false;
            pos = null;
        }
    }

    private static void drawHud(GuiGraphics g, float partialTick) {
        double headingNow = lastHeading + Mth.wrapDegrees(shownHeading - lastHeading) * partialTick;
        Component line = !linked ? status : hasShip ? status : Lang.tr("gui.no_physics");
        Component title = linked ? mode.label() : Lang.tr("status.no_connection");
        boolean alarm = !linked || mode == ApMode.OFF || mode == ApMode.RECOVER;
        FlightOverlay.terminal(g, headingNow, Mth.lerp(partialTick, lastSpeed, shownSpeed),
                Mth.lerp(partialTick, lastAlt, shownAlt), line, linked && hasShip ? MissionHud.WHITE : MissionHud.RED,
                title, alarm ? MissionHud.RED : MissionHud.WHITE);
    }
}
