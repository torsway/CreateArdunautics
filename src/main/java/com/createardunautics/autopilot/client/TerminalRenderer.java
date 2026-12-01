package com.createardunautics.autopilot.client;

import com.createardunautics.CreateArdunauticsClient;
import com.createardunautics.autopilot.TerminalBlock;
import com.createardunautics.autopilot.TerminalBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import net.createmod.catnip.animation.LerpedFloat;
import net.createmod.catnip.math.AngleHelper;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Terminal keys as partial models and only the client flying it sees held ones sink
 */
public class TerminalRenderer implements BlockEntityRenderer<TerminalBlockEntity> {

    private static final int ROW_ONE = 6;
    private static final int ROW_TWO = 7;
    private static final int SPACEBAR = ROW_ONE + ROW_TWO;
    private static final float TRAVEL = -3 / 64F;
    private static final LerpedFloat[] KEYS = new LerpedFloat[SPACEBAR + 1];

    static {
        for (int i = 0; i < KEYS.length; i++) {
            KEYS[i] = LerpedFloat.linear().startWithValue(0.0);
        }
    }

    public TerminalRenderer(BlockEntityRendererProvider.Context context) {
    }

    // held has one bit per model key held down
    static void tick(int held) {
        for (int i = 0; i < KEYS.length; i++) {
            KEYS[i].chase((held >> i & 1) != 0 ? 1.0 : 0.0, 0.4F, LerpedFloat.Chaser.EXP);
            KEYS[i].tickChaser();
        }
    }

    static void resetKeys() {
        for (LerpedFloat key : KEYS) {
            key.startWithValue(0.0);
        }
    }

    @Override
    public void render(TerminalBlockEntity be, float partialTick, PoseStack ms, MultiBufferSource buffer, int light,
            int overlay) {
        VertexConsumer vb = buffer.getBuffer(RenderType.cutout());
        BlockState state = be.getBlockState();
        BlockPos pos = be.getBlockPos();
        boolean flying = TerminalControl.isFlying(pos);
        ms.pushPose();
        ms.translate(0.5F, 0.25F, 0.5F);
        ms.mulPose(Axis.YP.rotationDegrees(AngleHelper.horizontalAngle(state.getValue(TerminalBlock.FACING))));
        for (int i = 0; i < ROW_ONE; i++) {
            ms.pushPose();
            ms.translate(-5 / 16F + i / 8F, 1 / 16F, 2 / 16F);
            renderKey(ms, vb, state, CreateArdunauticsClient.TERMINAL_KEY, light, flying, i, partialTick);
            ms.popPose();
        }
        for (int i = 0; i < ROW_TWO; i++) {
            ms.pushPose();
            ms.translate(-6 / 16F + i / 8F, 0F, 4 / 16F);
            renderKey(ms, vb, state, CreateArdunauticsClient.TERMINAL_KEY, light, flying, ROW_ONE + i, partialTick);
            ms.popPose();
        }
        ms.translate(0F, -1 / 16F, 6 / 16F);
        renderKey(ms, vb, state, CreateArdunauticsClient.TERMINAL_KEY_SPACEBAR, light, flying, SPACEBAR, partialTick);
        ms.popPose();
    }

    private static void renderKey(PoseStack ms, VertexConsumer vb, BlockState state, PartialModel model, int light,
            boolean flying, int index, float partialTick) {
        if (flying) {
            ms.translate(0F, TRAVEL * KEYS[index].getValue(partialTick), 0F);
        }
        CachedBuffers.partial(model, state).light(light).renderInto(ms, vb);
    }
}
