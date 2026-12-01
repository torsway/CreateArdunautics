package com.createardunautics.mixin;

import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Server view distance to restore the chunk store to since the player's own can be smaller
 */
@Mixin(Options.class)
public interface OptionsServerViewAccessor {

    @Accessor("serverRenderDistance")
    int createardunautics$getServerRenderDistance();
}
