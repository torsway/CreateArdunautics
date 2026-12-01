package com.createardunautics.autopilot.client;

import com.createardunautics.core.Lang;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Mission Crafters HUD
 */

final class MissionHud {

    record Status(Component text, int color) {
    }

    static final int WHITE = 0xFFFFFFFF;
    static final int RED = 0xFFFF4F42;

    private static final int BLACK = 0xFF000000;
    private static final int MARK = 0xFFE23A30;
    private static final int HORIZON_MID = 0xFF2C7A1E;
    private static final int TAPE_FACE = 0x58FFFFFF;
    private static final int TAPE_EDGE = 0xB0FFFFFF;
    private static final int HEADING_FACE = 0xA0B4C4F2;
    private static final int HEADING_H = 13;
    private static final int ROW_H = 9;
    private static final int READOUT_H = 11;
    private static final int OSD_MARK = 0xFFFFC040;

    private static final int OVER_TAPE_EDGE = 8;
    private static final int OVER_TAPE_W = 36;
    private static final int OVER_TAPE_HALF = 100;
    private static final int OVER_HEADING_HALF = 170;
    private static final int OVER_HEADING_Y = 10;
    private static final int OVER_TEXT_GAP = 5;

    private static final int CROSS_INNER = 7;
    private static final int CROSS_ARM = 22;
    private static final int LINE_END = 164;
    private static final int BANK_IN = 168;
    private static final int BANK_OUT = 194;
    private static final int PITCH_REACH = 112;

    private static final int[] SKY = {0xFFC4DFF2, 0xFFABCFF0, 0xFF93BEEE, 0xFF7CADEC, 0xFF669CE9, 0xFF528BE6};
    private static final int[] GROUND = {0xFF9BB824, 0xFF8BA620, 0xFF7B931C, 0xFF6B8018, 0xFF5B6D14, 0xFF4B5A10};

    private static final int[] ROLL_MARKS = {-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60};

    // own 3 by 5 pixel digits because the game font would fill the gaps between lines
    private static final int TINY_W = 3;
    private static final int TINY_H = 5;
    private static final int[] TINY = {
        0b111_101_101_101_111, 0b010_110_010_010_111, 0b111_001_111_100_111, 0b111_001_111_001_111,
        0b101_101_111_001_001, 0b111_100_111_001_111, 0b111_100_111_101_111, 0b111_001_001_001_001,
        0b111_101_111_101_111, 0b111_101_111_001_111,
    };
    private static final int TINY_MINUS = 0b000_000_111_000_000;
    private static final int[][] AROUND = {{-1, -1}, {0, -1}, {1, -1}, {-1, 0}, {1, 0}, {-1, 1}, {0, 1}, {1, 1}};

    private final GuiGraphics g;
    private final Font font;
    // the free part of the picture between the tapes and under the heading
    private final int x0, x1, zoneY0, zoneY1;
    private final int cx, cy;

    private MissionHud(GuiGraphics g, Font font, int x0, int x1, int zoneY0, int zoneY1) {
        this.g = g;
        this.font = font;
        this.x0 = x0;
        this.x1 = x1;
        this.zoneY0 = zoneY0;
        this.zoneY1 = zoneY1;
        this.cx = (x0 + x1) / 2;
        this.cy = (zoneY0 + zoneY1) / 2;
    }

    // roll and pitch in radians with right wing down and nose up positive
    static void draw(GuiGraphics g, Font font, int boxX0, int boxY0, int boxX1, int boxY1, double roll, double pitch,
            double heading, double speed, double alt, List<Status> status, List<Component> warnings) {
        int width = boxX1 - boxX0;
        List<List<Status>> rows = flow(font, status, width - 4);
        int zoneY0 = boxY0 + HEADING_H;
        int zoneY1 = boxY1 - rows.size() * ROW_H - 2;
        int tapeW = Mth.clamp(width / 6, 26, 36);
        MissionHud hud = new MissionHud(g, font, boxX0 + tapeW, boxX1 - tapeW, zoneY0, zoneY1);
        double pxPerDeg = Math.max(1.3, (zoneY1 - zoneY0) / 70.0);
        double pitchDeg = Math.toDegrees(pitch);
        g.drawManaged(() -> {
            hud.horizon(boxX0, boxY0, boxX1, boxY1, roll, pitchDeg * pxPerDeg);
            hud.ladder(roll, pitchDeg, pxPerDeg);
            hud.rollScale(roll);
            hud.aircraft();
            int half = Math.max(18, (zoneY1 - zoneY0) * 36 / 100);
            hud.tape(boxX0, boxX0 + tapeW, half, speed, true, Lang.tr("gui.ap.hud.speed", Math.round(speed)));
            hud.tape(boxX1 - tapeW, boxX1, half, alt, false, Lang.tr("gui.ap.hud.alt", Math.round(alt)));
            hud.headingTape(boxX0, boxY0, boxX1, heading);
            hud.warnings(warnings);
            hud.status(rows, boxX0 + 2, boxX1 - 2, zoneY1 + 1);
        });
    }

    static void instruments(GuiGraphics g, Font font, double heading, double speed, double alt, Component status,
            int statusColor, Component mode, int modeColor) {
        MissionHud hud = new MissionHud(g, font, 0, Canvas.WIDTH, 0, Canvas.HEIGHT);
        int left = OVER_TAPE_EDGE;
        int right = Canvas.WIDTH - OVER_TAPE_EDGE;
        int below = hud.cy + OVER_TAPE_HALF + OVER_TEXT_GAP;
        g.drawManaged(() -> {
            hud.tape(left, left + OVER_TAPE_W, OVER_TAPE_HALF, speed, true, Lang.tr("gui.ap.hud.speed", Math.round(speed)));
            hud.tape(right - OVER_TAPE_W, right, OVER_TAPE_HALF, alt, false, Lang.tr("gui.ap.hud.alt", Math.round(alt)));
            hud.headingTape(hud.cx - OVER_HEADING_HALF, OVER_HEADING_Y, hud.cx + OVER_HEADING_HALF, heading);
            hud.outlined(status.getString(), left, below, statusColor);
            hud.outlined(mode.getString(), right - font.width(mode), below, modeColor);
        });
    }

    // focal in canvas units per unit of tan(angle)
    static void attitude(GuiGraphics g, Font font, double roll, double pitchDeg, double focal) {
        MissionHud hud = new MissionHud(g, font, 0, Canvas.WIDTH, 0, Canvas.HEIGHT);
        g.drawManaged(() -> {
            hud.pitchScale(pitchDeg, focal);
            hud.fixedLines();
            hud.bankMarks(roll);
            hud.crosshair();
        });
    }

    private void pitchScale(double pitchDeg, double focal) {
        for (int deg = -90; deg <= 90; deg += 5) {
            double rel = pitchDeg - deg;
            if (Math.abs(rel) >= 85.0) {
                continue;
            }
            int y = cy + (int) Math.round(focal * Math.tan(Math.toRadians(rel)));
            if (Math.abs(y - cy) > PITCH_REACH) {
                continue;
            }
            int half = deg == 0 ? 20 : deg % 10 == 0 ? 13 : 6;
            bar(cx - half, y, cx + half + 1, WHITE);
            // no labels on the crosshair's row
            if (deg % 10 == 0 && Math.abs(y - cy) > 4) {
                tiny(deg, cx + half + 4, y - TINY_H / 2);
                tiny(deg, cx - half - 3 - tinyWidth(deg), y - TINY_H / 2);
            }
        }
    }

    private void fixedLines() {
        bar(cx - LINE_END, cy, cx - CROSS_ARM, WHITE);
        bar(cx + CROSS_ARM + 1, cy, cx + LINE_END + 1, WHITE);
    }

    private void bankMarks(double roll) {
        double cos = Math.cos(roll);
        double sin = Math.sin(roll);
        for (int side = -1; side <= 1; side += 2) {
            int ax = cx + (int) Math.round(side * BANK_IN * cos);
            int ay = cy + (int) Math.round(side * BANK_IN * sin);
            int bx = cx + (int) Math.round(side * BANK_OUT * cos);
            int by = cy + (int) Math.round(side * BANK_OUT * sin);
            line(ax - 1, ay - 1, bx - 1, by - 1, BLACK, 3);
            line(ax, ay, bx, by, OSD_MARK, 1);
        }
    }

    private void crosshair() {
        bar(cx - CROSS_ARM, cy, cx - CROSS_INNER, OSD_MARK);
        bar(cx + CROSS_INNER + 1, cy, cx + CROSS_ARM + 1, OSD_MARK);
        for (int side = -1; side <= 1; side += 2) {
            int x = cx + side * CROSS_INNER;
            g.fill(x - 1, cy, x + 2, cy + 6, BLACK);
            g.fill(x, cy, x + 1, cy + 5, OSD_MARK);
        }
        g.fill(cx - 2, cy - 2, cx + 3, cy + 3, BLACK);
        g.fill(cx - 1, cy - 1, cx + 2, cy + 2, OSD_MARK);
    }

    private void bar(int from, int y, int to, int color) {
        g.fill(from - 1, y - 1, to + 1, y + 2, BLACK);
        g.fill(from, y, to, y + 1, color);
    }

    private static List<List<Status>> flow(Font font, List<Status> items, int width) {
        List<List<Status>> rows = new ArrayList<>();
        List<Status> row = new ArrayList<>();
        int used = 0;
        for (Status item : items) {
            int w = font.width(item.text()) + 6;
            if (!row.isEmpty() && used + w > width) {
                rows.add(row);
                row = new ArrayList<>();
                used = 0;
            }
            row.add(item);
            used += w;
        }
        rows.add(row);
        return rows;
    }

    // horizon

    private void horizon(int boxX0, int boxY0, int boxX1, int boxY1, double roll, double pitchPx) {
        double sin = Math.sin(roll);
        double cos = Math.cos(roll);
        double bandH = Math.max(6.0, (zoneY1 - zoneY0) / 12.0);
        for (int y = boxY0; y < boxY1; y++) {
            double dy = y + 0.5 - cy;
            int start = boxX0;
            int color = band((boxX0 + 0.5 - cx) * sin + dy * cos - pitchPx, bandH);
            for (int x = boxX0 + 1; x < boxX1; x++) {
                int next = band((x + 0.5 - cx) * sin + dy * cos - pitchPx, bandH);
                if (next != color) {
                    g.fill(start, y, x, y + 1, color);
                    start = x;
                    color = next;
                }
            }
            g.fill(start, y, boxX1, y + 1, color);
        }
    }

    private static int band(double below, double bandH) {
        int[] bands = below < 0 ? SKY : GROUND;
        return bands[Math.min(bands.length - 1, (int) (Math.abs(below) / bandH))];
    }

    // rungs stay inside the roll scale so the two never cross at any bank
    private void ladder(double roll, double pitchDeg, double pxPerDeg) {
        double sin = Math.sin(roll);
        double cos = Math.cos(roll);
        int span = x1 - x0;
        int radius = rollRadius();
        double longHalf = Math.min(span * 0.22, radius * 0.6);
        for (int deg = -90; deg <= 90; deg += 5) {
            double v = (pitchDeg - deg) * pxPerDeg;
            double half = deg % 10 == 0 ? longHalf : longHalf / 2.0;
            if (deg == 0) {
                rung(sin, cos, span * 1.5, v, WHITE);
                rung(sin, cos, half, v, HORIZON_MID);
            } else if (Math.hypot(half, v) <= radius - 2) {
                rung(sin, cos, half, v, WHITE);
            } else {
                continue;
            }
            if (deg % 10 == 0) {
                int w = tinyWidth(deg);
                double at = longHalf + 3 + w / 2.0;
                if (rollLabelled() && Math.hypot(at + w / 2.0, v) > radius - 2) {
                    continue;
                }
                int lx = cx + (int) Math.round(-at * cos + v * sin) - w / 2;
                int ly = cy + (int) Math.round(at * sin + v * cos) - TINY_H / 2;
                if (labelFits(lx, ly, w)) {
                    tiny(deg, lx, ly);
                }
            }
        }
    }

    private void rung(double sin, double cos, double half, double v, int color) {
        line(cx + (int) Math.round(-half * cos + v * sin), cy + (int) Math.round(half * sin + v * cos),
                cx + (int) Math.round(half * cos + v * sin), cy + (int) Math.round(-half * sin + v * cos), color, 1);
    }

    private boolean rollLabelled() {
        return cy - zoneY0 >= 34;
    }

    private int rollRadius() {
        return Math.min(cy - zoneY0 - (rollLabelled() ? 12 : 3), (x1 - x0) / 2 - 2);
    }

    private void rollScale(double roll) {
        int radius = rollRadius();
        if (radius < 14) {
            return;
        }
        double turn = Math.toRadians(1);
        for (int i = -60 * radius / 20; i <= 60 * radius / 20; i++) {
            double a = i * 20.0 / radius * turn - roll;
            dot(cx + (int) Math.round(radius * Math.sin(a)), cy - (int) Math.round(radius * Math.cos(a)), WHITE, 1);
        }
        for (int mark : ROLL_MARKS) {
            double a = mark * turn - roll;
            double sin = Math.sin(a);
            double cos = Math.cos(a);
            int tick = Math.abs(mark) % 30 == 0 || Math.abs(mark) == 45 ? 4 : 2;
            line(cx + (int) Math.round(radius * sin), cy - (int) Math.round(radius * cos),
                    cx + (int) Math.round((radius + tick) * sin), cy - (int) Math.round((radius + tick) * cos), WHITE, 1);
            if (rollLabelled() && Math.abs(mark) >= 30) {
                int w = tinyWidth(Math.abs(mark));
                int lx = cx + (int) Math.round((radius + 8) * sin) - w / 2;
                int ly = cy - (int) Math.round((radius + 8) * cos) - TINY_H / 2;
                if (labelFits(lx, ly, w)) {
                    tiny(Math.abs(mark), lx, ly);
                }
            }
        }
        for (int i = 0; i < 4; i++) {
            g.fill(cx - i, cy - radius + 2 + i, cx + i + 1, cy - radius + 3 + i, MARK);
        }
    }

    // inside the picture and clear of the level bars
    private boolean labelFits(int x, int y, int w) {
        if (x <= x0 || x + w >= x1 || y <= zoneY0 || y + TINY_H >= zoneY1) {
            return false;
        }
        int reach = barLength() + 4;
        return Math.abs(y + TINY_H / 2 - cy) >= 6 || x >= x0 + reach && x + w <= x1 - reach;
    }

    private int barLength() {
        return Math.max(8, (x1 - x0) / 7);
    }

    private void aircraft() {
        int wing = Math.max(12, (x1 - x0) / 5);
        int drop = wing * 2 / 5;
        line(cx - wing, cy + drop, cx, cy, MARK, 2);
        line(cx + wing, cy + drop, cx, cy, MARK, 2);
        int bar = barLength();
        g.fill(x0 + 2, cy, x0 + 2 + bar, cy + 2, MARK);
        g.fill(x1 - 2 - bar, cy, x1 - 2, cy + 2, MARK);
    }

    // tapes

    private void tape(int left, int right, int half, double value, boolean speedSide, Component reading) {
        int top = cy - half;
        int bottom = cy + half;
        g.fill(left, top, right, bottom, TAPE_FACE);
        frame(left, top, right, bottom, TAPE_EDGE);
        int stepPx = Mth.clamp(half / 3, 11, 26);
        double pxPerUnit = stepPx / 5.0;
        g.enableScissor(left, top, right, bottom);
        int first = (int) Math.floor((value - half / pxPerUnit) / 5.0) * 5 - 5;
        for (int unit = first; unit <= value + half / pxPerUnit + 5; unit += 5) {
            if (speedSide && unit < 0) {
                continue;
            }
            int y = cy - (int) Math.round((unit - value) * pxPerUnit);
            int mid = y - stepPx / 2;
            String text = String.valueOf(unit);
            boolean clear = Math.abs(y - cy) >= READOUT_H / 2 + 5;
            if (speedSide) {
                g.fill(right - 4, y, right - 1, y + 1, WHITE);
                g.fill(right - 3, mid, right - 1, mid + 1, WHITE);
                if (clear) {
                    outlined(text, right - 6 - font.width(text), y - 3, WHITE);
                }
            } else {
                g.fill(left + 1, y, left + 4, y + 1, WHITE);
                g.fill(left + 1, mid, left + 3, mid + 1, WHITE);
                if (clear) {
                    outlined(text, left + 6, y - 3, WHITE);
                }
            }
        }
        g.disableScissor();
        int w = font.width(reading) + 5;
        int boxX = speedSide ? left : right - w;
        g.fill(boxX, cy - READOUT_H / 2, boxX + w, cy + READOUT_H / 2 + 1, BLACK);
        for (int i = 1; i <= READOUT_H / 2; i++) {
            int x = speedSide ? boxX + w - 1 + i : boxX - i;
            g.fill(x, cy - READOUT_H / 2 + i, x + 1, cy + READOUT_H / 2 + 1 - i, BLACK);
        }
        g.drawString(font, reading, boxX + 3, cy - 3, WHITE, false);
    }

    private void headingTape(int boxX0, int boxY0, int boxX1, double heading) {
        int bottom = boxY0 + HEADING_H;
        g.fill(boxX0, boxY0, boxX1, bottom, HEADING_FACE);
        double pxPerDeg = (boxX1 - boxX0) / 120.0;
        int labelStep = 15 * pxPerDeg >= font.width("345") + 6 ? 15 : 30;
        int mid = (boxX0 + boxX1) / 2;
        String reading = String.valueOf(Math.floorMod(Math.round(heading), 360));
        int readingW = font.width(reading) + 8;
        g.enableScissor(boxX0, boxY0, boxX1, bottom);
        int first = (int) Math.floor((heading - 70.0) / 5.0) * 5;
        for (int deg = first; deg <= heading + 70.0; deg += 5) {
            int x = mid + (int) Math.round((deg - heading) * pxPerDeg);
            int tick = deg % 15 == 0 ? 3 : 1;
            g.fill(x, bottom - tick, x + 1, bottom, WHITE);
            if (Math.floorMod(deg, labelStep) == 0) {
                String text = compass(Math.floorMod(deg, 360));
                if (Math.abs(x - mid) > (readingW + font.width(text)) / 2 + 1) {
                    outlined(text, x - font.width(text) / 2, boxY0 + 2, WHITE);
                }
            }
        }
        g.disableScissor();
        g.fill(mid - readingW / 2, boxY0, mid - readingW / 2 + readingW, bottom, WHITE);
        g.drawString(font, reading, mid - font.width(reading) / 2, boxY0 + 3, BLACK, false);
    }

    private static String compass(int deg) {
        return switch (deg) {
            case 0 -> "N";
            case 45 -> "NE";
            case 90 -> "E";
            case 135 -> "SE";
            case 180 -> "S";
            case 225 -> "SW";
            case 270 -> "W";
            case 315 -> "NW";
            default -> String.valueOf(deg);
        };
    }

    // text

    private void warnings(List<Component> lines) {
        int y = zoneY1 - 10;
        for (Component line : lines) {
            if (y < cy + 6) {
                return;
            }
            String text = font.plainSubstrByWidth(line.getString(), x1 - x0 - 4);
            outlined(text, cx - font.width(text) / 2, y, RED);
            y -= 10;
        }
    }

    private void status(List<List<Status>> rows, int left, int right, int top) {
        int y = top;
        for (List<Status> row : rows) {
            Status first = row.get(0);
            Status last = row.get(row.size() - 1);
            if (row.size() == 1) {
                outlined(first.text().getString(), (left + right - font.width(first.text())) / 2, y, first.color());
            } else {
                int lastX = right - font.width(last.text());
                outlined(first.text().getString(), left, y, first.color());
                outlined(last.text().getString(), lastX, y, last.color());
                if (row.size() == 3) {
                    Status middle = row.get(1);
                    int gapX0 = left + font.width(first.text());
                    outlined(middle.text().getString(), (gapX0 + lastX - font.width(middle.text())) / 2, y, middle.color());
                }
            }
            y += ROW_H;
        }
    }

    private static int tinyWidth(int value) {
        return String.valueOf(value).length() * (TINY_W + 1) - 1;
    }

    private void tiny(int value, int x, int y) {
        String text = String.valueOf(value);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < text.length(); i++) {
                char digit = text.charAt(i);
                int bits = digit == '-' ? TINY_MINUS : TINY[digit - '0'];
                int left = x + i * (TINY_W + 1);
                for (int row = 0; row < TINY_H; row++) {
                    for (int col = 0; col < TINY_W; col++) {
                        if ((bits >> (TINY_W * TINY_H - 1 - row * TINY_W - col) & 1) == 0) {
                            continue;
                        }
                        if (pass == 0) {
                            g.fill(left + col - 1, y + row, left + col + 2, y + row + 1, BLACK);
                            g.fill(left + col, y + row - 1, left + col + 1, y + row + 2, BLACK);
                        } else {
                            g.fill(left + col, y + row, left + col + 1, y + row + 1, WHITE);
                        }
                    }
                }
            }
        }
    }

    private void outlined(String text, int x, int y, int color) {
        for (int[] offset : AROUND) {
            g.drawString(font, text, x + offset[0], y + offset[1], BLACK, false);
        }
        g.drawString(font, text, x, y, color, false);
    }

    // pixels

    private void frame(int left, int top, int right, int bottom, int color) {
        g.fill(left, top, right, top + 1, color);
        g.fill(left, bottom - 1, right, bottom, color);
        g.fill(left, top + 1, left + 1, bottom - 1, color);
        g.fill(right - 1, top + 1, right, bottom - 1, color);
    }

    private void line(int ax, int ay, int bx, int by, int color, int size) {
        int dx = Math.abs(bx - ax);
        int dy = -Math.abs(by - ay);
        int sx = ax < bx ? 1 : -1;
        int sy = ay < by ? 1 : -1;
        int error = dx + dy;
        int x = ax;
        int y = ay;
        while (true) {
            dot(x, y, color, size);
            if (x == bx && y == by) {
                return;
            }
            int twice = error * 2;
            if (twice >= dy) {
                error += dy;
                x += sx;
            }
            if (twice <= dx) {
                error += dx;
                y += sy;
            }
        }
    }

    private void dot(int x, int y, int color, int size) {
        if (x >= x0 && x + size <= x1 && y >= zoneY0 && y + size <= zoneY1) {
            g.fill(x, y, x + size, y + size, color);
        }
    }
}
