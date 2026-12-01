package com.createardunautics.autopilot;

import com.createardunautics.autopilot.flight.AeroLaw;
import com.createardunautics.autopilot.flight.FlightState;
import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData;
import java.lang.reflect.Field;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import org.joml.Vector3d;

/**
 * The world's air pressure and force law read from the game and never assumed
 */
final class WorldAero {

    private static final String LIFT_FIX_MOD = "ldfix";
    private static final String LIFT_FIX_CONFIG = "com.aerofix.ldfix.AerofixConfig";

    private static volatile AeroLaw law = AeroLaw.SABLE;
    private static volatile long lawRead = Long.MIN_VALUE;

    private WorldAero() {
    }

    // safe on the physics thread where the sails call it too
    static double pressure(Level level, double x, double y, double z) {
        try {
            double p = DimensionPhysicsData.getAirPressure(level, new Vector3d(x, y, z));
            if (Double.isFinite(p)) {
                return p;
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("autopilot air pressure", "-", t);
        }
        return FlightState.airPressure(y);
    }

    // any thread and looked up at once before the first refresh since physics can run first
    static AeroLaw law() {
        if (!lawKnown) {
            look();
        }
        return law;
    }

    private static volatile boolean lawKnown;

    static void refresh(long gameTime) {
        if (lawRead != Long.MIN_VALUE && Math.abs(gameTime - lawRead) < 100) {
            return;
        }
        lawRead = gameTime;
        look();
    }

    private static synchronized void look() {
        AeroLaw found = AeroLaw.SABLE;
        try {
            if (ModList.get() != null && ModList.get().isLoaded(LIFT_FIX_MOD)) {
                found = AeroLaw.LIFT_FIX;
                Class<?> config = Class.forName(LIFT_FIX_CONFIG);
                found = AeroLaw.liftFix(value(config, "LIFT_TUNING", 0.16), value(config, "PARALLEL_DRAG_TUNING", 0.35),
                        value(config, "DIRECTIONLESS_DRAG_TUNING", 0.1), value(config, "NORMAL_DRAG_SOFTCAP", 50.0),
                        value(config, "LIFT_SOFTCAP", 40.0));
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            // the mod is there but not as expected so its defaults stand
        }
        law = found;
        lawKnown = true;
    }

    private static double value(Class<?> config, String name, double fallback) {
        try {
            Field field = config.getField(name);
            Object holder = field.get(null);
            Object got = holder.getClass().getMethod("get").invoke(holder);
            if (got instanceof Number number && Double.isFinite(number.doubleValue())) {
                return number.doubleValue();
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
        }
        return fallback;
    }
}
