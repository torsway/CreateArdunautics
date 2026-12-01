package com.createardunautics.autopilot.client;

import com.createardunautics.CreateArdunautics;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Look of the BlockPilot screen in Mission Planner's colours and pixel art
 */
final class MissionUi {

    static final int BACKGROUND = 0xFF262728;
    static final int CONTROL = 0xFF434445;
    static final int GREEN = 0xFF94C11F;
    static final int TEXT = 0xFFFFFFFF;
    static final int FIELD = 0xFF1C1D1E;

    static final int LOGO_W = 104;
    static final int LOGO_H = 16;
    static final int ICON = 16;
    static final int LED = 7;
    static final int VEHICLE = 32;
    static final int INFO = 32;
    static final int KEY_H = 13;

    static final int ICON_DATA = 0;
    static final int ICON_PLAN = 1;
    static final int ICON_PARAMS = 2;
    static final int ICON_IO = 3;

    static final int LED_OFF = 0;
    static final int LED_GREEN = 1;
    static final int LED_RED = 2;

    static final int TARGET = 9;

    static final int BUTTON_READY = 0;
    static final int BUTTON_HOVER = 1;
    static final int BUTTON_ON = 2;
    static final int BUTTON_BLOCKED = 3;

    private static final ResourceLocation ATLAS = ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID,
            "textures/gui/blockpilot/atlas.png");
    private static final int ATLAS_W = 160;
    private static final int ATLAS_H = 133;
    private static final int ROW_ICONS = 20;
    private static final int ROW_VEHICLES = 37;
    private static final int ROW_VEHICLES_DARK = ROW_VEHICLES + VEHICLE;
    private static final int ROW_INFO = ROW_VEHICLES_DARK + VEHICLE;
    private static final int COLUMN_LEDS = 64;
    private static final int COLUMN_TARGET = 85;
    private static final int COLUMN_PLANE = 94;
    private static final int PLANE_CELL = 17;
    static final double PLANE_NOSE = PLANE_CELL / 2.0;

    private MissionUi() {
    }

    static void logo(GuiGraphics g, int x, int y) {
        sprite(g, x, y, 0, 0, LOGO_W, LOGO_H);
    }

    static void icon(GuiGraphics g, int x, int y, int icon) {
        sprite(g, x, y, icon * ICON, ROW_ICONS, ICON, ICON);
    }

    static void led(GuiGraphics g, int x, int y, int state) {
        sprite(g, x, y, COLUMN_LEDS + state * LED, ROW_ICONS, LED, LED);
    }

    static void target(GuiGraphics g, int x, int y) {
        sprite(g, x, y, COLUMN_TARGET, ROW_ICONS, TARGET, TARGET);
    }

    // atlas pictures in the order of VehicleType
    static void vehicle(GuiGraphics g, int x, int y, int vehicle, boolean open) {
        sprite(g, x, y, vehicle * VEHICLE, open ? ROW_VEHICLES : ROW_VEHICLES_DARK, VEHICLE, VEHICLE);
    }

    static void info(GuiGraphics g, int x, int y) {
        sprite(g, x, y, 0, ROW_INFO, INFO, INFO);
    }

    static int keycap(GuiGraphics g, Font font, int x, int y, Component name) {
        return keycap(g, font, x, y, name, FIELD, TEXT);
    }

    static int keycap(GuiGraphics g, Font font, int x, int y, Component name, int rim, int text) {
        int w = Math.max(KEY_H, font.width(name) + 6);
        g.fill(x, y, x + w, y + KEY_H, rim);
        g.fill(x + 1, y + 1, x + w - 1, y + KEY_H - 1, CONTROL);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFF6A6C6E);
        g.fill(x + 1, y + KEY_H - 2, x + w - 1, y + KEY_H - 1, 0xFF2E2F30);
        g.drawString(font, name, x + (w - font.width(name)) / 2, y + 3, text, false);
        return w;
    }

    // yaw in radians
    static void plane(GuiGraphics g, int x, int y, double yaw) {
        g.pose().pushPose();
        g.pose().translate(x + 0.5F, y + 0.5F, 0.0F);
        g.pose().mulPose(Axis.ZP.rotation((float) yaw));
        g.pose().translate(-PLANE_CELL / 2.0F, -PLANE_CELL / 2.0F, 0.0F);
        sprite(g, 0, 0, COLUMN_PLANE, ROW_ICONS, PLANE_CELL, PLANE_CELL);
        g.pose().popPose();
    }

    static void button(GuiGraphics g, Font font, int x, int y, int w, int h, Component label, int look) {
        int edge;
        int face;
        int top;
        int bottom;
        int text;
        switch (look) {
            case BUTTON_HOVER -> {
                edge = 0xFF3D5206;
                face = 0xFFA9D33A;
                top = 0xFFD3E8A0;
                bottom = 0xFF83A81B;
                text = 0xFF2A3A03;
            }
            case BUTTON_ON -> {
                edge = GREEN;
                face = 0xFF1C1D1E;
                top = 0xFF1C1D1E;
                bottom = 0xFF1C1D1E;
                text = GREEN;
            }
            case BUTTON_BLOCKED -> {
                edge = 0xFF1C1D1E;
                face = CONTROL;
                top = 0xFF505152;
                bottom = 0xFF38393A;
                text = 0xFF929496;
            }
            default -> {
                edge = 0xFF3D5206;
                face = GREEN;
                top = 0xFFB7DA55;
                bottom = 0xFF6F9117;
                text = 0xFF2A3A03;
            }
        }
        g.fill(x, y, x + w, y + h, edge);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, face);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, top);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, bottom);
        String fitted = font.plainSubstrByWidth(label.getString(), w - 4);
        g.drawString(font, fitted, x + (w - font.width(fitted)) / 2, y + (h - 7) / 2, text, false);
    }

    static void field(GuiGraphics g, int x, int y, int w, int h, boolean focused, boolean hovered) {
        g.fill(x, y, x + w, y + h, focused || hovered ? (focused ? GREEN : 0xFF6A6C6E) : CONTROL);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, FIELD);
    }

    private static void sprite(GuiGraphics g, int x, int y, int u, int v, int w, int h) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(ATLAS, x, y, u, v, w, h, ATLAS_W, ATLAS_H);
        RenderSystem.disableBlend();
    }
}
