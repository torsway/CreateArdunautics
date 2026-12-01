package com.createardunautics.autopilot.client;

import com.createardunautics.core.Lang;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;

/**
 * Window to change the terminal's keys opened with shift and right click
 */
public class TerminalScreen extends CanvasScreen {

    private static final int WINDOW_W = 452;
    private static final int WINDOW_H = 196;
    private static final int HEADER_H = 42;
    private static final int MARGIN = 14;
    private static final int COLUMN_W = 142;
    private static final int ROW_H = 18;
    private static final int MODE_ROW_H = ROW_H - 2;
    private static final int GRID = 16;
    private static final int GRID_LINE = 0xFF2B2C2D;
    private static final int SECTION = 0xFFBFC1C3;
    private static final int LABEL_GAP = 5;
    private static final int WATERMARK_SCALE = 3;
    private static final float WATERMARK_ALPHA = 0.07F;
    private static final int RESET_H = 16;
    private static final TerminalBinding[] MODE_KEYS = {TerminalBinding.MODE_FBWA, TerminalBinding.MODE_FBWB,
            TerminalBinding.MODE_AUTO, TerminalBinding.MODE_RTL, TerminalBinding.MODE_LOITER,
            TerminalBinding.MODE_TAKEOFF, TerminalBinding.MODE_OFF};

    private final List<Cap> caps = new ArrayList<>();
    private TerminalBinding armed;
    private int resetX0, resetY0, resetX1, resetY1;

    private record Cap(TerminalBinding binding, int x0, int y0, int x1, int y1) {
    }

    public TerminalScreen() {
        super(Component.translatable("block.createardunautics.ap_terminal"));
    }

    @Override
    protected void init() {
        fitCanvas();
        winX0 = (width - WINDOW_W) / 2;
        winY0 = (height - WINDOW_H) / 2;
        winX1 = winX0 + WINDOW_W;
        winY1 = winY0 + WINDOW_H;
        resetX1 = winX1 - MARGIN;
        resetX0 = resetX1 - font.width(Lang.tr("gui.terminal.reset")) - 16;
        resetY0 = winY0 + (HEADER_H - RESET_H) / 2;
        resetY1 = resetY0 + RESET_H;
    }

    @Override
    protected void renderCanvas(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderScreen(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(winX0, winY0, winX1, winY1, MissionUi.BACKGROUND);
        for (int x = winX0 + GRID; x < winX1; x += GRID) {
            g.fill(x, winY0 + HEADER_H, x + 1, winY1, GRID_LINE);
        }
        for (int y = winY0 + HEADER_H + GRID; y < winY1; y += GRID) {
            g.fill(winX0, y, winX1, y + 1, GRID_LINE);
        }
        watermark(g);
        g.fill(winX0, winY0, winX1, winY0 + HEADER_H, MissionUi.FIELD);
        drawFrame(g, winX0 - 1, winY0 - 1, winX1 + 1, winY1 + 1, 0xFF000000);
        drawFrame(g, winX0, winY0, winX1, winY1, MissionUi.CONTROL);
        g.fill(winX0, winY0, winX1, winY0 + 1, MissionUi.GREEN);
        MissionUi.info(g, winX0 + MARGIN, winY0 + (HEADER_H - MissionUi.INFO) / 2);
        g.drawString(font, title, winX0 + MARGIN + MissionUi.INFO + 8, winY0 + (HEADER_H - 7) / 2, MissionUi.TEXT, false);
    }

    private void watermark(GuiGraphics g) {
        int size = MissionUi.INFO * WATERMARK_SCALE;
        g.flush();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, WATERMARK_ALPHA);
        g.pose().pushPose();
        g.pose().translate(winX1 - size - 6.0F, winY1 - size - 6.0F, 0.0F);
        g.pose().scale(WATERMARK_SCALE, WATERMARK_SCALE, 1.0F);
        MissionUi.info(g, 0, 0);
        g.pose().popPose();
        g.flush();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected void renderScreen(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderScreen(g, mouseX, mouseY, partialTick);
        caps.clear();
        int top = winY0 + HEADER_H + 10;
        int x = winX0 + MARGIN;
        flightColumn(g, x, top, mouseX, mouseY);
        modesColumn(g, x + COLUMN_W, top, mouseX, mouseY);
        terminalColumn(g, x + COLUMN_W * 2, top, mouseX, mouseY);
        MissionUi.button(g, font, resetX0, resetY0, resetX1 - resetX0, RESET_H, Lang.tr("gui.terminal.reset"),
                inside(mouseX, mouseY, resetX0, resetY0, resetX1, resetY1) ? MissionUi.BUTTON_HOVER
                        : MissionUi.BUTTON_READY);
    }

    private void heading(GuiGraphics g, Component text, int x, int y) {
        g.drawString(font, text, x, y, SECTION, false);
    }

    private void flightColumn(GuiGraphics g, int x, int top, int mouseX, int mouseY) {
        heading(g, Lang.tr("gui.terminal.section.flight"), x, top);
        int y = top + ROW_H - 4;
        keys(g, x, y, Lang.tr("gui.terminal.key.pitch"), mouseX, mouseY,
                TerminalBinding.PITCH_DOWN, TerminalBinding.PITCH_UP);
        keys(g, x, y + ROW_H, Lang.tr("gui.terminal.key.roll"), mouseX, mouseY,
                TerminalBinding.ROLL_LEFT, TerminalBinding.ROLL_RIGHT);
        keys(g, x, y + ROW_H * 2, Lang.tr("gui.terminal.key.throttle"), mouseX, mouseY,
                TerminalBinding.THROTTLE_UP, TerminalBinding.THROTTLE_DOWN);
    }

    private void modesColumn(GuiGraphics g, int x, int top, int mouseX, int mouseY) {
        heading(g, Lang.tr("gui.terminal.section.modes"), x, top);
        int y = top + ROW_H - 4;
        for (int i = 0; i < MODE_KEYS.length; i++) {
            keys(g, x, y + i * MODE_ROW_H, MODE_KEYS[i].mode.label(), mouseX, mouseY, MODE_KEYS[i]);
        }
    }

    private void terminalColumn(GuiGraphics g, int x, int top, int mouseX, int mouseY) {
        heading(g, Lang.tr("gui.terminal.section.terminal"), x, top);
        int y = top + ROW_H - 4;
        fixed(g, x, y, Lang.tr("gui.terminal.key.control"), Lang.tr("gui.terminal.keycap.rmb"));
        keys(g, x, y + ROW_H, Lang.tr("gui.terminal.key.drop"), mouseX, mouseY, TerminalBinding.DROP);
        keys(g, x, y + ROW_H * 2, Lang.tr("gui.terminal.key.missioncrafter"), mouseX, mouseY,
                TerminalBinding.WINDOW);
        keys(g, x, y + ROW_H * 3, Lang.tr("gui.terminal.key.hud"), mouseX, mouseY, TerminalBinding.HUD);
        fixed(g, x, y + ROW_H * 4, Lang.tr("gui.terminal.key.exit"), Component.literal("ESC"));
    }

    private void keys(GuiGraphics g, int x, int y, Component label, int mouseX, int mouseY,
            TerminalBinding... bindings) {
        int at = x;
        for (TerminalBinding binding : bindings) {
            boolean waiting = binding == armed;
            Component name = waiting ? Component.literal("...") : TerminalBinding.keycap(binding.key());
            int w = Math.max(MissionUi.KEY_H, font.width(name) + 6);
            boolean lit = waiting || inside(mouseX, mouseY, at, y, at + w, y + MissionUi.KEY_H);
            MissionUi.keycap(g, font, at, y, name, lit ? MissionUi.GREEN : MissionUi.FIELD,
                    waiting ? MissionUi.GREEN : binding.clashes() ? MissionHud.RED : MissionUi.TEXT);
            caps.add(new Cap(binding, at, y, at + w, y + MissionUi.KEY_H));
            at += w + 2;
        }
        g.drawString(font, label, at - 2 + LABEL_GAP, y + 3, MissionUi.TEXT, false);
    }

    private void fixed(GuiGraphics g, int x, int y, Component label, Component cap) {
        int w = MissionUi.keycap(g, font, x, y, cap);
        g.drawString(font, label, x + w + LABEL_GAP, y + 3, MissionUi.TEXT, false);
    }

    private static boolean inside(double x, double y, int x0, int y0, int x1, int y1) {
        return x >= x0 && x < x1 && y >= y0 && y < y1;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        double x = canvasX(mouseX);
        double y = canvasY(mouseY);
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            for (Cap cap : caps) {
                if (inside(x, y, cap.x0(), cap.y0(), cap.x1(), cap.y1())) {
                    armed = cap.binding();
                    click();
                    return true;
                }
            }
            if (inside(x, y, resetX0, resetY0, resetX1, resetY1)) {
                TerminalBinding.resetAll();
                armed = null;
                click();
                return true;
            }
        }
        armed = null;
        return super.mouseClicked(x, y, button);
    }

    // ESC stays the terminal's way out so it is never bound
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (armed != null) {
            if (keyCode != GLFW.GLFW_KEY_ESCAPE && keyCode != GLFW.GLFW_KEY_UNKNOWN) {
                armed.bind(keyCode);
            }
            armed = null;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void click() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }
}
