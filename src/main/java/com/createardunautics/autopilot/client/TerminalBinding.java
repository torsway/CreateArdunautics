package com.createardunautics.autopilot.client;

import com.createardunautics.autopilot.flight.ApMode;
import com.createardunautics.core.Lang;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

/**
 * Control terminal keys of this player kept in the game's config folder for every world
 */
enum TerminalBinding {
    PITCH_DOWN(GLFW.GLFW_KEY_W, 1, null),
    PITCH_UP(GLFW.GLFW_KEY_S, 7, null),
    ROLL_LEFT(GLFW.GLFW_KEY_A, 6, null),
    ROLL_RIGHT(GLFW.GLFW_KEY_D, 8, null),
    THROTTLE_UP(GLFW.GLFW_KEY_LEFT_SHIFT, 9, null),
    THROTTLE_DOWN(GLFW.GLFW_KEY_LEFT_CONTROL, 10, null),
    MODE_FBWA(GLFW.GLFW_KEY_1, 0, ApMode.FBWA),
    MODE_FBWB(GLFW.GLFW_KEY_2, 1, ApMode.FBWB),
    MODE_AUTO(GLFW.GLFW_KEY_3, 2, ApMode.AUTO),
    MODE_RTL(GLFW.GLFW_KEY_4, 3, ApMode.LAND),
    MODE_LOITER(GLFW.GLFW_KEY_5, 4, ApMode.LOITER),
    MODE_TAKEOFF(GLFW.GLFW_KEY_6, 5, ApMode.TAKEOFF),
    MODE_OFF(GLFW.GLFW_KEY_0, 12, ApMode.OFF),
    DROP(GLFW.GLFW_KEY_SPACE, 13, null),
    WINDOW(GLFW.GLFW_KEY_M, 11, null),
    HUD(GLFW.GLFW_KEY_H, -1, null);

    private static final String FILE = "createardunautics-terminal.properties";
    private static boolean loaded;

    final int defaultKey;
    // bit of the model's key that sinks while this one is held or -1 for none
    final int modelKey;
    final ApMode mode;
    private int key;

    TerminalBinding(int defaultKey, int modelKey, ApMode mode) {
        this.defaultKey = defaultKey;
        this.modelKey = modelKey;
        this.mode = mode;
        this.key = defaultKey;
    }

    int key() {
        load();
        return key;
    }

    void bind(int newKey) {
        load();
        key = newKey;
        save();
    }

    boolean clashes() {
        int own = key();
        for (TerminalBinding other : values()) {
            if (other != this && other.key() == own) {
                return true;
            }
        }
        return false;
    }

    static void resetAll() {
        load();
        for (TerminalBinding binding : values()) {
            binding.key = binding.defaultKey;
        }
        save();
    }

    private String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve(FILE);
    }

    private static void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path file = file();
        if (!Files.isRegularFile(file)) {
            return;
        }
        Properties stored = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            stored.load(reader);
        } catch (Exception e) {
            com.createardunautics.core.CrashGuard.note("terminal keys unreadable, defaults used: " + e.getMessage());
            return;
        }
        for (TerminalBinding binding : values()) {
            String name = stored.getProperty(binding.id());
            if (name == null) {
                continue;
            }
            try {
                InputConstants.Key parsed = InputConstants.getKey(name.trim());
                if (parsed.getType() == InputConstants.Type.KEYSYM && parsed.getValue() != GLFW.GLFW_KEY_UNKNOWN
                        && parsed.getValue() != GLFW.GLFW_KEY_ESCAPE) {
                    binding.key = parsed.getValue();
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void save() {
        Properties stored = new Properties();
        for (TerminalBinding binding : values()) {
            stored.setProperty(binding.id(), InputConstants.Type.KEYSYM.getOrCreate(binding.key).getName());
        }
        try {
            Files.createDirectories(file().getParent());
            try (Writer writer = Files.newBufferedWriter(file(), StandardCharsets.UTF_8)) {
                stored.store(writer, "Create Ardunautics control terminal keys");
            }
        } catch (Exception e) {
            com.createardunautics.core.CrashGuard.note("terminal keys not saved: " + e.getMessage());
        }
    }

    // signs as the US layout prints them which is how GLFW numbers the keys
    static Component keycap(int key) {
        if (key == GLFW.GLFW_KEY_SPACE) {
            return Lang.tr("gui.terminal.keycap.space");
        }
        if (key > GLFW.GLFW_KEY_SPACE && key <= GLFW.GLFW_KEY_GRAVE_ACCENT) {
            return Component.literal(String.valueOf((char) key));
        }
        if (key >= GLFW.GLFW_KEY_F1 && key <= GLFW.GLFW_KEY_F25) {
            return Component.literal("F" + (key - GLFW.GLFW_KEY_F1 + 1));
        }
        if (key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9) {
            return Component.literal("NUM" + (key - GLFW.GLFW_KEY_KP_0));
        }
        String name = switch (key) {
            case GLFW.GLFW_KEY_LEFT_SHIFT -> "SHIFT";
            case GLFW.GLFW_KEY_RIGHT_SHIFT -> "R SHIFT";
            case GLFW.GLFW_KEY_LEFT_CONTROL -> "CTRL";
            case GLFW.GLFW_KEY_RIGHT_CONTROL -> "R CTRL";
            case GLFW.GLFW_KEY_LEFT_ALT -> "ALT";
            case GLFW.GLFW_KEY_RIGHT_ALT -> "R ALT";
            case GLFW.GLFW_KEY_TAB -> "TAB";
            case GLFW.GLFW_KEY_ENTER -> "ENTER";
            case GLFW.GLFW_KEY_KP_ENTER -> "NUM ENTER";
            case GLFW.GLFW_KEY_BACKSPACE -> "BKSP";
            case GLFW.GLFW_KEY_CAPS_LOCK -> "CAPS";
            case GLFW.GLFW_KEY_INSERT -> "INS";
            case GLFW.GLFW_KEY_DELETE -> "DEL";
            case GLFW.GLFW_KEY_HOME -> "HOME";
            case GLFW.GLFW_KEY_END -> "END";
            case GLFW.GLFW_KEY_PAGE_UP -> "PGUP";
            case GLFW.GLFW_KEY_PAGE_DOWN -> "PGDN";
            case GLFW.GLFW_KEY_UP -> "↑";
            case GLFW.GLFW_KEY_DOWN -> "↓";
            case GLFW.GLFW_KEY_LEFT -> "←";
            case GLFW.GLFW_KEY_RIGHT -> "→";
            case GLFW.GLFW_KEY_KP_ADD -> "NUM+";
            case GLFW.GLFW_KEY_KP_SUBTRACT -> "NUM-";
            case GLFW.GLFW_KEY_KP_MULTIPLY -> "NUM*";
            case GLFW.GLFW_KEY_KP_DIVIDE -> "NUM/";
            case GLFW.GLFW_KEY_KP_DECIMAL -> "NUM.";
            case GLFW.GLFW_KEY_ESCAPE -> "ESC";
            default -> null;
        };
        return name != null ? Component.literal(name) : InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName();
    }
}
