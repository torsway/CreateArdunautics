package com.createardunautics.autopilot.client;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.remoteview.client.RemoteViewClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Control terminals HUD
 */

@EventBusSubscriber(modid = CreateArdunautics.MODID, value = Dist.CLIENT)
public final class FlightOverlay {

    private static final Canvas CANVAS = new Canvas();

    private FlightOverlay() {
    }

    /**
     * @param roll    right wing down positive, radians
     * @param pitchDeg nose up positive, degrees
     * @param fov      vertical field of view of the picture, degrees
     */
    public static void monitor(GuiGraphics graphics, double roll, double pitchDeg, double fov) {
        Minecraft minecraft = Minecraft.getInstance();
        pass(minecraft, graphics, () -> {
            // canvas units per unit of tan(angle)
            double focal = minecraft.getWindow().getHeight() / CANVAS.pixelScale / 2.0
                    / Math.tan(Math.toRadians(Math.max(10.0, Math.min(170.0, fov))) / 2.0);
            MissionHud.attitude(graphics, minecraft.font, roll, pitchDeg, focal);
        });
    }

    static void terminal(GuiGraphics graphics, double heading, double speed, double alt, Component status,
            int statusColor, Component mode, int modeColor) {
        Minecraft minecraft = Minecraft.getInstance();
        pass(minecraft, graphics, () -> MissionHud.instruments(graphics, minecraft.font, heading, speed, alt, status,
                statusColor, mode, modeColor));
    }

    private static void pass(Minecraft minecraft, GuiGraphics graphics, Runnable painter) {
        graphics.flush();
        CANVAS.fit(minecraft);
        CANVAS.draw(minecraft, graphics, painter);
        CANVAS.blitOver(minecraft, graphics);
    }

    // picture takes as much memory as the screen so it only stays while something shows it
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!TerminalControl.isActive() && !RemoteViewClient.isActive()) {
            CANVAS.release();
        }
    }
}
