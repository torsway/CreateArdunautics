package com.createardunautics.mixin;

import com.createardunautics.core.CrashGuard;
import com.createardunautics.remoteview.RemoteViewServer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ships near a remote camera sync to its viewer as if the player stood at the lens
 */
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelTrackingSystem", remap = false)
public class SableCameraTrackingMixin {

    @Inject(method = "shouldLoad", at = @At("HEAD"), cancellable = true)
    private void createardunautics$trackAroundRemoteCamera(Player player, Vector3dc entityPosition,
            CallbackInfoReturnable<Boolean> cir) {
        try {
            Vec3 camera = RemoteViewServer.cameraPosition(player.getUUID());
            if (camera == null) {
                return;
            }
            double range = dev.ryanhcode.sable.SableConfig.SUB_LEVEL_TRACKING_RANGE.getAsDouble();
            if (entityPosition.distanceSquared(camera.x, camera.y, camera.z) < range * range) {
                cir.setReturnValue(true);
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);          // never break ship tracking over this
        }
    }
}
