package com.createardunautics.autopilot;

import com.simibubi.create.content.equipment.wrench.WrenchItem;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Kinetic servo numbered by its autopilot with old fixed axis variants kept for placed ones
 */
public class ServoControllerBlock extends RotatedPillarKineticBlock implements IBE<ServoControllerBlockEntity> {

    private final ControlChannel channel;

    // channel is fixed in the block or null for a numbered servo
    public ServoControllerBlock(Properties properties, ControlChannel channel) {
        super(properties);
        this.channel = channel;
    }

    public ControlChannel getChannel() {
        return channel;
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        return face.getAxis() == state.getValue(AXIS);
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return state.getValue(AXIS);
    }

    @Override
    public Class<ServoControllerBlockEntity> getBlockEntityClass() {
        return ServoControllerBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends ServoControllerBlockEntity> getBlockEntityType() {
        return com.createardunautics.CreateArdunautics.SERVO_CONTROLLER_BLOCK_ENTITY.get();
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof ServoControllerBlockEntity servo) {
            CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            if (tag.hasUUID(Autopilot2Block.BIND_KEY)) {
                servo.setBound(tag.getUUID(Autopilot2Block.BIND_KEY));
            }
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof ServoControllerBlockEntity servo) {
            if (!player.isShiftKeyDown()) {
                servo.toggleMode(player);
            } else if (!servo.isBearingMode()) {
                servo.recenter();
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    // wrench in bearing mode toggles a side here before onWrenched can turn the block
    @Override
    protected net.minecraft.world.ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level,
            BlockPos pos, Player player, net.minecraft.world.InteractionHand hand, BlockHitResult hit) {
        if (stack.getItem() instanceof WrenchItem
                && level.getBlockEntity(pos) instanceof ServoControllerBlockEntity servo
                && servo.isBearingMode()) {
            if (!level.isClientSide) {
                servo.toggleSide(player, hit.getLocation());
            }
            return net.minecraft.world.ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        return super.useItemOn(stack, state, level, pos, player, hand, hit);
    }
}
