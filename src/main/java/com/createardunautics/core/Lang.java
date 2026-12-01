package com.createardunautics.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Translatable text so each player reads the mod in their own language
 */
public final class Lang {

    private static final String PREFIX = "createardunautics.";

    private Lang() {
    }

    public static MutableComponent tr(String key, Object... args) {
        return Component.translatable(PREFIX + key, args);
    }

    public static String num(String format, double value) {
        return String.format(Locale.ROOT, format, value);
    }

    private static final String TUNE = PREFIX + "tune.", TUNE_LOG = PREFIX + "tunelog.";

    // the mod's own English strings since logs are English whatever the game's language
    private static volatile Map<String, String> english;

    private static Map<String, String> english() {
        Map<String, String> map = english;
        if (map == null) {
            map = new HashMap<>();
            try (InputStream in = Lang.class.getResourceAsStream("/assets/createardunautics/lang/en_us.json")) {
                if (in != null) {
                    JsonObject strings = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    for (Map.Entry<String, JsonElement> e : strings.entrySet()) {
                        map.put(e.getKey(), e.getValue().getAsString());
                    }
                }
            } catch (Exception e) {
                CrashGuard.rethrowIfFatal(e);
            }
            english = map;
        }
        return map;
    }

    // English text for a log
    public static String english(Component text) {
        StringBuilder out = new StringBuilder();
        render(out, text, false);
        return out.toString().strip();
    }

    // English text for the tune log file with the short tunelog wording of a tune key where there is one
    public static String forLog(Component line) {
        StringBuilder out = new StringBuilder();
        render(out, line, true);
        return out.toString().strip();
    }

    private static void render(StringBuilder out, Component text, boolean tuneLog) {
        if (text.getContents() instanceof TranslatableContents t) {
            Map<String, String> en = english();
            String key = t.getKey();
            String log = tuneLog && key.startsWith(TUNE) ? TUNE_LOG + key.substring(TUNE.length()) : key;
            String pattern = en.containsKey(log) ? en.get(log) : en.containsKey(key) ? en.get(key) : Language.getInstance().getOrDefault(key);
            fill(out, pattern, t.getArgs(), tuneLog);
        } else {
            text.getContents().visit(part -> {
                out.append(part);
                return Optional.empty();
            });
        }
        for (Component sibling : text.getSiblings()) {
            render(out, sibling, tuneLog);
        }
    }

    // %s %1$s and %% as the game reads them
    private static void fill(StringBuilder out, String pattern, Object[] args, boolean tuneLog) {
        int next = 0;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c != '%' || i + 1 >= pattern.length()) {
                out.append(c);
                continue;
            }
            char d = pattern.charAt(i + 1);
            if (d == '%') {
                out.append('%');
                i++;
            } else if (d == 's') {
                arg(out, args, next++, tuneLog);
                i++;
            } else {
                int j = i + 1;
                while (j < pattern.length() && Character.isDigit(pattern.charAt(j))) {
                    j++;
                }
                if (j > i + 1 && j + 1 < pattern.length() && pattern.charAt(j) == '$' && pattern.charAt(j + 1) == 's') {
                    arg(out, args, Integer.parseInt(pattern.substring(i + 1, j)) - 1, tuneLog);
                    i = j + 1;
                } else {
                    out.append(c);
                }
            }
        }
    }

    private static void arg(StringBuilder out, Object[] args, int i, boolean tuneLog) {
        if (i < 0 || i >= args.length) {
            return;
        }
        if (args[i] instanceof Component c) {
            render(out, c, tuneLog);
        } else {
            out.append(args[i]);
        }
    }
}
