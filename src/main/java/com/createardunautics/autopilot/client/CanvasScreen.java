package com.createardunautics.autopilot.client;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A window over the dimmed game drawn on the fixed Canvas */

abstract class CanvasScreen extends Screen {

    private static final int DIM = 0xA0000000;

    private final Canvas canvas = new Canvas();

    // real pixels scale to one canvas unit
    protected double pixelScale = 1.0;

    // the window with the game in view around it
    protected int winX0, winY0, winX1, winY1;

    protected CanvasScreen(Component title) {
        super(title);
    }

    protected void fitCanvas() {
        canvas.fit(minecraft);
        pixelScale = canvas.pixelScale;
        width = Canvas.WIDTH;
        height = Canvas.HEIGHT;
    }

    @Override
    public void removed() {
        super.removed();
        canvas.release();
    }

    protected void drawFrame(GuiGraphics g, int x0, int y0, int x1, int y1, int color) {
        g.fill(x0, y0, x1, y0 + 1, color);
        g.fill(x0, y1 - 1, x1, y1, color);
        g.fill(x0, y0, x0 + 1, y1, color);
        g.fill(x1 - 1, y0, x1, y1, color);
    }

    protected double canvasX(double guiX) {
        Window window = minecraft.getWindow();
        return (guiX * window.getWidth() / window.getGuiScaledWidth() - canvas.originX) / pixelScale;
    }

    protected double canvasY(double guiY) {
        Window window = minecraft.getWindow();
        return (guiY * window.getHeight() / window.getGuiScaledHeight() - canvas.originY) / pixelScale;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // the true screen
        graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), DIM);
        graphics.flush();
        Window window = minecraft.getWindow();
        // from the cursor itself the arguments of render() are rounded to the player's GUI units
        int canvasX = (int) ((minecraft.mouseHandler.xpos() * window.getWidth() / window.getScreenWidth() - canvas.originX)
                / pixelScale);
        int canvasY = (int) ((minecraft.mouseHandler.ypos() * window.getHeight() / window.getScreenHeight() - canvas.originY)
                / pixelScale);
        canvas.draw(minecraft, graphics, () -> renderCanvas(graphics, canvasX, canvasY, partialTick));
        canvas.blit(minecraft, graphics, winX0 - 1, winY0 - 1, winX1 + 1, winY1 + 1);
    }

    protected abstract void renderCanvas(GuiGraphics graphics, int mouseX, int mouseY, float partialTick);

    protected void renderScreen(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
