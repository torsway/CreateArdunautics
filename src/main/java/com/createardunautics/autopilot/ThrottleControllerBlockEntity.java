package com.createardunautics.autopilot;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Autopilot throttle as redstone 1 to 15 with idle at 1 to keep engines lit and 0 when off
 */
public class ThrottleControllerBlockEntity extends BlockEntity {

    private UUID bound;
    private int power;

    public ThrottleControllerBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.THROTTLE_CONTROLLER_BLOCK_ENTITY.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ThrottleControllerBlockEntity be) {
        // every tick since skipped ticks add dead time to the TECS thrust loop
        Autopilot2BlockEntity ap = AutopilotRegistry.get(be.bound, be);
        int newPower = 0;
        if (ap != null && ap.isEngaged()) {
            double throttle = Mth.clamp(ap.channelValue(ControlChannel.THROTTLE), 0.0, 1.0);
            newPower = 1 + (int) Math.round(throttle * 14.0);
        }
        if (newPower != be.power) {
            be.power = newPower;
            be.setChanged();
            level.updateNeighborsAt(pos, state.getBlock());
        }
        PlateBlock.show(level, pos, state, newPower > 0);
    }

    public int getPower() {
        return power;
    }

    public void setBound(UUID id) {
        bound = id;
        setChanged();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (bound != null) {
            tag.putUUID("ApBound", bound);
        }
        tag.putInt("Power", power);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        bound = tag.hasUUID("ApBound") ? tag.getUUID("ApBound") : null;
        power = tag.getInt("Power");
    }
}
