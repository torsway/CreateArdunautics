package com.createardunautics.autopilot.client;

import com.createardunautics.autopilot.Autopilot2Networking;
import com.createardunautics.autopilot.VehicleType;
import com.createardunautics.core.Lang;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Window where a new BlockPilot picks what it is going to fly
 */
final class VehicleScreen extends CanvasScreen {

    private static final int CELL_W = 60;
    private static final int CELL_H = 52;
    private static final int CELL_GAP = 4;
    private static final int MARGIN = 8;
    private static final int TITLE_H = 14;
    private static final int ICON_TOP = 5;
    private static final int LABEL_TOP = ICON_TOP + MissionUi.VEHICLE + 4;
    private static final int CELL_FRAME = 0xFF2E2F30;
    private static final int CLOSED_TEXT = 0xFF606264;

    private final BlockPos pos;
    private final boolean openUi;

    VehicleScreen(Autopilot2Networking.PickVehiclePayload payload) {
        super(Lang.tr("gui.ap.vehicle.title"));
        pos = payload.pos();
        openUi = payload.openUi();
    }

    @Override
    protected void init() {
        fitCanvas();
        VehicleType[] vehicles = VehicleType.values();
        int windowW = vehicles.length * (CELL_W + CELL_GAP) - CELL_GAP + 2 * MARGIN;
        int windowH = MARGIN + TITLE_H + CELL_H + MARGIN;
        winX0 = (width - windowW) / 2;
        winY0 = (height - windowH) / 2;
        winX1 = winX0 + windowW;
        winY1 = winY0 + windowH;
        for (VehicleType vehicle : vehicles) {
            addRenderableWidget(new VehicleButton(vehicle, winX0 + MARGIN + vehicle.ordinal() * (CELL_W + CELL_GAP),
                    winY0 + MARGIN + TITLE_H));
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return super.mouseClicked(canvasX(mouseX), canvasY(mouseY), button);
    }

    @Override
    protected void renderCanvas(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderScreen(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(winX0, winY0, winX1, winY1, MissionUi.BACKGROUND);
        drawFrame(graphics, winX0 - 1, winY0 - 1, winX1 + 1, winY1 + 1, 0xFF000000);
        drawFrame(graphics, winX0, winY0, winX1, winY1, MissionUi.CONTROL);
        graphics.fill(winX0, winY0, winX1, winY0 + 1, MissionUi.GREEN);
        graphics.drawString(font, title, (winX0 + winX1 - font.width(title)) / 2, winY0 + MARGIN, MissionUi.TEXT, false);
    }

    private final class VehicleButton extends AbstractButton {

        private final VehicleType vehicle;

        VehicleButton(VehicleType vehicle, int x, int y) {
            super(x, y, CELL_W, CELL_H, vehicle.label());
            this.vehicle = vehicle;
            active = vehicle.available();
        }

        @Override
        public void onPress() {
            PacketDistributor.sendToServer(new Autopilot2Networking.SetVehiclePayload(pos, vehicle.ordinal(), openUi));
            onClose();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x0 = getX();
            int y0 = getY();
            boolean lit = active && isHoveredOrFocused();
            g.fill(x0, y0, x0 + width, y0 + height, active ? MissionUi.CONTROL : MissionUi.FIELD);
            drawFrame(g, x0, y0, x0 + width, y0 + height, lit ? MissionUi.GREEN : CELL_FRAME);
            MissionUi.vehicle(g, x0 + (width - MissionUi.VEHICLE) / 2, y0 + ICON_TOP, vehicle.ordinal(), active);
            Component label = getMessage();
            g.drawString(font, label, x0 + (width - font.width(label)) / 2, y0 + LABEL_TOP,
                    !active ? CLOSED_TEXT : lit ? MissionUi.GREEN : MissionUi.TEXT, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
