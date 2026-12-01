package com.createardunautics.autopilot;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * IO endpoint of an autopilot and a gyro output without one sends 15 for no gyro hold
 */
public class IoBlockEntity extends BlockEntity {

    private UUID bound;
    // a re-bind to the same autopilot keeps the number or the player's row is orphaned
    private UUID indexOwner;
    private int ioIndex = -1;
    private int outPower;
    private boolean gyroOutput;
    private int pendingGyro = -1;

    public IoBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.AP_IO_BLOCK_ENTITY.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, IoBlockEntity be) {
        Autopilot2BlockEntity ap = AutopilotRegistry.get(be.bound, be);
        if (ap == null) {
            be.setOutPower(level, state, be.gyroOutput ? 15 : 0);
            be.showPowered(level, be.outPower > 0 || level.getBestNeighborSignal(pos) > 0);
            return;
        }
        if (be.ioIndex >= 0 && be.indexOwner == null) {
            be.indexOwner = ap.getApId();                  // a number saved without its owner is kept
            be.setChanged();
        } else if (be.ioIndex < 0 || !ap.getApId().equals(be.indexOwner)) {
            be.ioIndex = ap.allocateIoIndex();
            be.indexOwner = ap.getApId();
            be.setChanged();
        }
        ap.ioHeartbeat(be.ioIndex);
        if (be.pendingGyro >= 0) {
            ap.setIoConf(be.ioIndex, true, be.pendingGyro);
            be.pendingGyro = -1;
            be.setChanged();
        }
        if (ap.ioPulsing(be.ioIndex)) {
            // a plan's output pulses any role and an input stops reading so it does not hear itself
            be.setOutPower(level, state, 15);
            be.showPowered(level, true);
            return;
        }
        int[] conf = ap.ioConf(be.ioIndex);
        boolean gyro = conf[0] != 0 && (conf[1] == Autopilot2BlockEntity.IO_OUT_GYRO_ROLL
                || conf[1] == Autopilot2BlockEntity.IO_OUT_GYRO_PITCH);
        if (gyro != be.gyroOutput) {
            be.gyroOutput = gyro;
            be.setChanged();
        }
        if (conf[0] == 0) {
            be.setOutPower(level, state, 0);
            be.pushInput(level, pos, ap);
        } else {
            int power = switch (conf[1]) {
                case Autopilot2BlockEntity.IO_OUT_GYRO_ROLL -> ap.gyroSignal(false);
                case Autopilot2BlockEntity.IO_OUT_GYRO_PITCH -> ap.gyroSignal(true);
                case Autopilot2BlockEntity.IO_OUT_KEY -> ap.keyHeld(conf[2]) ? 15 : 0;
                default -> ap.isDropActive() ? 15 : 0;
            };
            be.setOutPower(level, state, power);
            be.showPowered(level, power > 0);
        }
    }

    private void pushInput(Level level, BlockPos pos, Autopilot2BlockEntity ap) {
        boolean powered = level.getBestNeighborSignal(pos) > 0;
        ap.ioInputLevel(ioIndex, powered);
        showPowered(level, powered);
    }

    private void showPowered(Level level, boolean powered) {
        PlateBlock.show(level, worldPosition, getBlockState(), powered);
    }

    private void setOutPower(Level level, BlockState state, int power) {
        if (power != outPower) {
            outPower = power;
            setChanged();
            // neighbours of neighbours too since strong power runs on through a solid block
            level.updateNeighborsAt(worldPosition, state.getBlock());
            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                level.updateNeighborsAt(worldPosition.relative(dir), state.getBlock());
            }
        }
    }

    public int getOutPower() {
        return outPower;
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
        if (indexOwner != null) {
            tag.putUUID("IoOwner", indexOwner);
        }
        tag.putInt("IoIndex", ioIndex);
        tag.putBoolean("GyroOutput", gyroOutput);
        if (pendingGyro >= 0) {
            tag.putBoolean("PitchAxis", pendingGyro == Autopilot2BlockEntity.IO_OUT_GYRO_PITCH);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        bound = tag.hasUUID("ApBound") ? tag.getUUID("ApBound") : null;
        indexOwner = tag.hasUUID("IoOwner") ? tag.getUUID("IoOwner") : null;
        ioIndex = tag.contains("IoIndex") ? tag.getInt("IoIndex") : -1;
        gyroOutput = tag.getBoolean("GyroOutput");
        if (tag.contains("PitchAxis")) {                   // only a former gyro controller has it
            pendingGyro = tag.getBoolean("PitchAxis") ? Autopilot2BlockEntity.IO_OUT_GYRO_PITCH
                    : Autopilot2BlockEntity.IO_OUT_GYRO_ROLL;
            gyroOutput = true;
        }
    }
}
