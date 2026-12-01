package com.createardunautics.mixin;

import com.createardunautics.remoteview.client.RemoteViewClient;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps synaxis from turning the remote camera with a control chair's ship
 */
@Pseudo
@Mixin(targets = "com.verr1.synaxis.compat.cameras.ExternalCameraHook", remap = false)
public class SynaxisForeignCameraMixin {

    @Inject(method = "disableSynaxisCameraTransform", at = @At("HEAD"), cancellable = true)
    private static void createardunautics$notTheRemoteCamera(CallbackInfoReturnable<Boolean> cir) {
        Entity camera = Minecraft.getInstance().getCameraEntity();
        if (RemoteViewClient.isRemoteCamera(camera)) {
            cir.setReturnValue(true);
        }
    }
}
