package com.createardunautics.remoteview;

import com.createardunautics.core.Lang;
import com.mojang.serialization.MapCodec;
import net.createmod.catnip.math.VoxelShaper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Fixed camera that binds a remote monitor item right clicked on it
 */
public class RemoteCameraBlock extends BaseEntityBlock {

    public static final DirectionProperty FACING = BlockStateProperties.FACING;
    public static final String BIND_KEY = "TallyhoCamBind";
    public static final String BIND_CRAFT_KEY = "TallyhoCamCraft";

    public static void writeBinding(CompoundTag tag, RemoteCameraBlockEntity camera) {
        tag.putUUID(BIND_KEY, camera.getCameraId());
        java.util.UUID craft = com.createardunautics.autopilot.SubLevelKey.craftId(camera.getLevel(), camera.getBlockPos());
        if (craft != null) {
            tag.putUUID(BIND_CRAFT_KEY, craft);
        } else {
            tag.remove(BIND_CRAFT_KEY);             // never leave a previous craft behind
        }
    }

    public static java.util.UUID boundCraft(CompoundTag tag) {
        return tag.hasUUID(BIND_CRAFT_KEY) ? tag.getUUID(BIND_CRAFT_KEY) : null;
    }

    // drawn facing up because VoxelShaper turns a horizontal base the wrong way round
    private static final VoxelShaper SHAPE = VoxelShaper.forDirectional(Shapes.or(Block.box(0, 0, 0, 16, 8, 16),
            Block.box(4, 8, 4, 12, 14, 12), Block.box(3, 14, 3, 13, 16, 13)), Direction.UP);

    public RemoteCameraBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(RemoteCameraBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        // faces the placer so it looks away from the face it is placed on
        return defaultBlockState().setValue(FACING, context.getNearestLookingDirection().getOpposite());
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE.get(state.getValue(FACING));
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public net.minecraft.world.level.block.entity.BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RemoteCameraBlockEntity(pos, state);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        boolean isMonitor = stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof RemoteMonitorBlock;
        if (!isMonitor) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof RemoteCameraBlockEntity camera) {
            CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            writeBinding(tag, camera);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            player.displayClientMessage(Lang.tr("msg.camera.monitor_bound"), true);
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }
}
