package com.createardunautics.autopilot.client;

import com.createardunautics.autopilot.Autopilot2Networking;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.createardunautics.core.Lang;
import net.minecraft.client.Minecraft;

/** Client-side routing for autopilot UI payloads and export file writing */
public final class Ap2ClientHooks {

    private Ap2ClientHooks() {
    }

    public static void handleUi(Autopilot2Networking.UiPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof Autopilot2Screen screen && screen.getPos().equals(payload.pos())) {
            screen.refresh(payload);
        } else if (payload.open() && mc.screen == null) {
            mc.setScreen(new Autopilot2Screen(payload));
        }
    }

    public static void handlePickVehicle(Autopilot2Networking.PickVehiclePayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen == null) {
            mc.setScreen(new VehicleScreen(payload));
        }
    }

    public static void handleTerminal(Autopilot2Networking.TerminalUiPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        switch (payload.openKind()) {
            case Autopilot2Networking.TerminalUiPayload.OPEN_MENU -> {
                TerminalControl.stop(null);
                if (mc.screen == null) {
                    mc.setScreen(new TerminalScreen());
                }
            }
            case Autopilot2Networking.TerminalUiPayload.OPEN_CONTROL -> {
                if (mc.screen != null) {
                    mc.setScreen(null);
                }
                TerminalControl.start(payload);
            }
            default -> TerminalControl.accept(payload);    // plain telemetry never opens anything
        }
    }

    // Writes the exported config into createardunautics_autopilot/name.txt in the instance folder
    public static void handleExport(Autopilot2Networking.ExportDataPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        String name = mc.screen instanceof Autopilot2Screen screen ? screen.exportFileName() : "autopilot";
        try {
            Path dir = mc.gameDirectory.toPath().resolve("createardunautics_autopilot");
            Files.createDirectories(dir);
            Path file = dir.resolve(name + ".txt");
            Files.writeString(file, payload.snbt(), StandardCharsets.UTF_8);
            if (mc.player != null) {
                mc.player.displayClientMessage(Lang.tr("msg.export.done", name), false);
            }
        } catch (Exception e) {
            if (mc.player != null) {
                mc.player.displayClientMessage(Lang.tr("msg.export.failed", String.valueOf(e.getMessage())), false);
            }
        }
    }

    // Reads a config file and returns its text
    public static String readImportFile(String name) {
        Minecraft mc = Minecraft.getInstance();
        try {
            Path file = mc.gameDirectory.toPath().resolve("createardunautics_autopilot").resolve(name + ".txt");
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception e) {
            if (mc.player != null) {
                mc.player.displayClientMessage(
                        Lang.tr("msg.import.read_failed", name, String.valueOf(e.getMessage())), false);
            }
            return null;
        }
    }
}
