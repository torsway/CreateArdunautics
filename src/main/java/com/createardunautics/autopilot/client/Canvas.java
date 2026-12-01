package com.createardunautics.autopilot.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

/**
 * One fixed canvas fitted into the real window whatever the monitor and GUI scale
 */
final class Canvas {


     // the one size all of this is laid out for window of another shape keeps the same picture

    static final int WIDTH = 853;
    static final int HEIGHT = 480;

    // real pixels scale to one canvas unit and where the canvas starts in the window
    double pixelScale = 1.0;
    int originX, originY;

    private TextureTarget target;
    private int targetScale;

    void fit(Minecraft minecraft) {
        Window window = minecraft.getWindow();
        pixelScale = Math.min(window.getWidth() / (double) WIDTH, window.getHeight() / (double) HEIGHT);
        originX = (int) ((window.getWidth() - WIDTH * pixelScale) / 2.0);
        originY = (int) ((window.getHeight() - HEIGHT * pixelScale) / 2.0);
        int scale = Math.max(1, (int) Math.ceil(pixelScale));
        if (target != null && scale == targetScale) {
            return;
        }
        release();
        targetScale = scale;
        target = new TextureTarget(WIDTH * scale, HEIGHT * scale, true, Minecraft.ON_OSX);
        target.setFilterMode(GL11.GL_LINEAR);
        target.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
    }

    void release() {
        if (target != null) {
            target.destroyBuffers();
            target = null;
        }
    }

    void draw(Minecraft minecraft, GuiGraphics graphics, Runnable painter) {
        Window window = minecraft.getWindow();
        int windowW = window.getWidth();
        int windowH = window.getHeight();
        double playerScale = window.getGuiScale();
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);
        window.setWidth(target.width);
        window.setHeight(target.height);
        window.setGuiScale(targetScale);
        graphics.pose().pushPose();
        graphics.pose().scale((float) (windowW / playerScale / WIDTH), (float) (windowH / playerScale / HEIGHT), 1.0F);
        try {
            painter.run();
            graphics.flush();
        } finally {
            graphics.pose().popPose();
            window.setWidth(windowW);
            window.setHeight(windowH);
            window.setGuiScale(playerScale);
            minecraft.getMainRenderTarget().bindWrite(true);
        }
    }

    void blit(Minecraft minecraft, GuiGraphics graphics, int left, int top, int right, int bottom) {
        RenderSystem.disableBlend();
        quad(minecraft, graphics, left, top, right, bottom);
    }

    void blitOver(Minecraft minecraft, GuiGraphics graphics) {
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        quad(minecraft, graphics, 0, 0, WIDTH, HEIGHT);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    private void quad(Minecraft minecraft, GuiGraphics graphics, int left, int top, int right, int bottom) {
        double guiScale = minecraft.getWindow().getGuiScale();
        float x0 = (float) ((originX + left * pixelScale) / guiScale);
        float y0 = (float) ((originY + top * pixelScale) / guiScale);
        float x1 = (float) ((originX + right * pixelScale) / guiScale);
        float y1 = (float) ((originY + bottom * pixelScale) / guiScale);
        float u0 = left / (float) WIDTH;
        float u1 = right / (float) WIDTH;
        // the target is stored bottom row first
        float v0 = 1.0F - top / (float) HEIGHT;
        float v1 = 1.0F - bottom / (float) HEIGHT;
        RenderSystem.setShaderTexture(0, target.getColorTextureId());
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        Matrix4f pose = graphics.pose().last().pose();
        BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        buffer.addVertex(pose, x0, y0, 0.0F).setUv(u0, v0);
        buffer.addVertex(pose, x0, y1, 0.0F).setUv(u0, v1);
        buffer.addVertex(pose, x1, y1, 0.0F).setUv(u1, v1);
        buffer.addVertex(pose, x1, y0, 0.0F).setUv(u1, v0);
        BufferUploader.drawWithShader(buffer.buildOrThrow());
    }
}
