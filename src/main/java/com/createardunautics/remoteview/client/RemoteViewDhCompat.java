package com.createardunautics.remoteview.client;

import com.createardunautics.core.CrashGuard;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;

/**
 * Shrinks the Distant Horizons LOD hole at the lens and is the only class naming DH
 */
final class RemoteViewDhCompat {

    // leaves a hole of about 5 blocks behind the lens
    private static final float VIEW_OVERDRAW = 0.05F;

    private static boolean applied;

    private RemoteViewDhCompat() {
    }

    static void enter() {
        if (applied) {
            return;
        }
        try {
            IDhApiConfigValue<Float> radius = DhApi.Delayed.configs.graphics().overdrawPreventionRadius();
            if (radius != null && radius.getCanBeOverrodeByApi()) {
                radius.setValue(VIEW_OVERDRAW);
                applied = true;
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("distant horizons overdraw override", "-", throwable);
        }
    }

    static void leave() {
        if (!applied) {
            return;
        }
        applied = false;
        try {
            DhApi.Delayed.configs.graphics().overdrawPreventionRadius().clearValue();
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
        }
    }
}
