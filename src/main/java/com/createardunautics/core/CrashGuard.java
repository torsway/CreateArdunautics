package com.createardunautics.core;

import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ReportedException;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import org.slf4j.Logger;

/**
 * Logs the throwables guards catch with the first in full and repeats throttled
 */
public final class CrashGuard {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long WARN_INTERVAL_MS = 10_000;

    private static final Set<String> STACK_LOGGED = ConcurrentHashMap.newKeySet();
    private static final Map<String, Long> LAST_WARN = new ConcurrentHashMap<>();

    private static volatile boolean active;

    private CrashGuard() {
    }

    public static boolean isActive() {
        return active;
    }

    public static void activate(FMLLoadCompleteEvent event) {
        active = true;
        LOGGER.info("[createardunautics/crashguard] mod loading complete — crash guards armed");
    }

    public static void rethrowIfFatal(Throwable throwable) {
        if (throwable instanceof OutOfMemoryError oom) {
            throw oom;
        }
    }

    // typed to return an exception so a call site can throw it and keep flow analysis
    public static RuntimeException sneaky(Throwable throwable) {
        return sneakyThrow(throwable);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(Throwable throwable) throws T {
        throw (T) throwable;
    }

    public static void note(String message) {
        LOGGER.warn("[createardunautics/crashguard] {}", message);
    }

    public static void report(String area, Object where, Throwable throwable) {
        Throwable cause = throwable;
        while (cause instanceof ReportedException reported && reported.getCause() != null) {
            cause = reported.getCause();
        }
        String key = area + "|" + cause.getClass().getName();
        long now = System.currentTimeMillis();
        if (STACK_LOGGED.add(key)) {
            LAST_WARN.put(key, now);
            LOGGER.error("[createardunautics/crashguard] {} at {} threw — intercepted, the game continues. First occurrence, full stack:",
                    area, where, cause);
            return;
        }
        Long last = LAST_WARN.get(key);
        if (last == null || now - last > WARN_INTERVAL_MS) {
            LAST_WARN.put(key, now);
            LOGGER.warn("[createardunautics/crashguard] {} at {} keeps throwing: {} (repeats throttled to one warning per 10 s)",
                    area, where, cause.toString());
        }
    }

    public static long backoffTicks(int failCount) {
        if (failCount <= 1) {
            return 20;
        }
        if (failCount == 2) {
            return 100;
        }
        if (failCount == 3) {
            return 200;
        }
        return 600;
    }

    public static long backoffMillis(int failCount) {
        return backoffTicks(failCount) * 50L;
    }
}
