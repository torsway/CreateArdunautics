package com.createardunautics.remoteview.client;

import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;

/**
 * Detached local camera that only gives Camera.setup a pose
 */
public class RemoteViewCameraEntity extends Entity {

    public RemoteViewCameraEntity(EntityType<?> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        this.setInvisible(true);
    }

    public void pushPose(double x, double y, double z, float yaw, float pitch) {
        this.xo = this.getX();
        this.yo = this.getY();
        this.zo = this.getZ();
        this.xRotO = this.getXRot();
        this.yRotO = this.getYRot();
        this.setPos(x, y, z);
        this.setYRot(yaw);
        this.setXRot(pitch);
    }

    // already interpolated by the caller so Camera.setup's own interpolation adds nothing
    public void framePose(double x, double y, double z, float yaw, float pitch) {
        snapPose(x, y, z, yaw, pitch);
    }

    public void snapPose(double x, double y, double z, float yaw, float pitch) {
        this.setPos(x, y, z);
        this.setYRot(yaw);
        this.setXRot(pitch);
        this.xo = x;
        this.yo = y;
        this.zo = z;
        this.xRotO = pitch;
        this.yRotO = yaw;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return false;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
    }
}
