package com.createardunautics.autopilot;

import com.createardunautics.core.Lang;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The BlockPilot autopilot block which takes the player's look direction as the nose
 */
public class Autopilot2Block extends BaseEntityBlock {

    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final String BIND_KEY = "TallyhoApBind";
    public static final String BIND_CRAFT_KEY = "TallyhoApCraft";

    public static void writeBinding(CompoundTag tag, Autopilot2BlockEntity ap) {
        tag.putUUID(BIND_KEY, ap.getApId());
        java.util.UUID craft = SubLevelKey.craftId(ap.getLevel(), ap.getBlockPos());
        if (craft != null) {
            tag.putUUID(BIND_CRAFT_KEY, craft);
        } else {
            tag.remove(BIND_CRAFT_KEY);            // never leave a previous craft behind
        }
    }

    public static java.util.UUID boundCraft(CompoundTag tag) {
        return tag.hasUUID(BIND_CRAFT_KEY) ? tag.getUUID(BIND_CRAFT_KEY) : null;
    }

    private static final VoxelShape SHAPE_NOSE_ALONG_Z = Shapes.or(
            Block.box(3, 0, 0, 13, 2, 16), Block.box(4, 1, 4, 12, 5, 12));
    private static final VoxelShape SHAPE_NOSE_ALONG_X = Shapes.or(
            Block.box(0, 0, 3, 16, 2, 13), Block.box(4, 1, 4, 12, 5, 12));

    public Autopilot2Block(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, net.minecraft.core.Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(Autopilot2Block::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection());
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (placer instanceof net.minecraft.server.level.ServerPlayer player
                && level.getBlockEntity(pos) instanceof Autopilot2BlockEntity ap && ap.getVehicle() == null) {
            Autopilot2Networking.sendPickVehicle(player, ap, false);
        }
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return state.getValue(FACING).getAxis() == Direction.Axis.X ? SHAPE_NOSE_ALONG_X : SHAPE_NOSE_ALONG_Z;
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new Autopilot2BlockEntity(com.createardunautics.CreateArdunautics.AUTOPILOT2_BLOCK_ENTITY.get(), pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide || type != com.createardunautics.CreateArdunautics.AUTOPILOT2_BLOCK_ENTITY.get()) {
            return null;
        }
        return createTickerHelper(type, com.createardunautics.CreateArdunautics.AUTOPILOT2_BLOCK_ENTITY.get(),
                Autopilot2BlockEntity::serverTick);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        boolean isController = stack.getItem() instanceof BlockItem blockItem
                && (blockItem.getBlock() instanceof ServoControllerBlock
                        || blockItem.getBlock() instanceof ThrottleControllerBlock
                        || blockItem.getBlock() instanceof IoBlock
                        || blockItem.getBlock() instanceof TerminalBlock);
        if (!isController) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof Autopilot2BlockEntity ap) {
            CustomData existing = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
            CompoundTag tag = existing.copyTag();
            writeBinding(tag, ap);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            boolean terminal = ((BlockItem) stack.getItem()).getBlock() instanceof TerminalBlock;
            player.displayClientMessage(Lang.tr(terminal ? "msg.terminal_bound" : "msg.controller_bound"), true);
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (!level.isClientSide && player instanceof net.minecraft.server.level.ServerPlayer serverPlayer
                && level.getBlockEntity(pos) instanceof Autopilot2BlockEntity ap) {
            if (ap.getVehicle() == null) {
                Autopilot2Networking.sendPickVehicle(serverPlayer, ap, true);
            } else {
                Autopilot2Networking.sendOpenUi(serverPlayer, ap);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
