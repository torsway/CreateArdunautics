package com.createardunautics;

import com.createardunautics.autopilot.client.TerminalRenderer;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * Client renderers and terminal key partials which must exist before the first model bake
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID, value = Dist.CLIENT)
public final class CreateArdunauticsClient {

    public static final PartialModel TERMINAL_KEY = PartialModel.of(
            ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "block/terminal/key"));
    public static final PartialModel TERMINAL_KEY_SPACEBAR = PartialModel.of(
            ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "block/terminal/key_spacebar"));

    private CreateArdunauticsClient() {
    }

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CreateArdunautics.REMOTE_VIEW_CAMERA.get(), NoopRenderer::new);
        event.registerBlockEntityRenderer(CreateArdunautics.AP_TERMINAL_BLOCK_ENTITY.get(), TerminalRenderer::new);
    }
}
