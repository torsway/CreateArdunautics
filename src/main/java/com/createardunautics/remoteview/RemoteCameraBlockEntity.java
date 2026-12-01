package com.createardunautics.remoteview;

import com.createardunautics.core.CrashGuard;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Fixed camera that looks the way it was placed and moves with its craft
 */
public class RemoteCameraBlockEntity extends BlockEntity {

    // blocks ahead of the centre so the camera's own model never shows in frame
    private static final double EYE_FORWARD_OFFSET = 2.0;

    private UUID cameraId = UUID.randomUUID();

    public RemoteCameraBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.REMOTE_CAMERA_BLOCK_ENTITY.get(), pos, state);
    }

    public UUID getCameraId() {
        return cameraId;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) {
            RemoteCameraRegistry.register(this);
        }
    }

    @Override
    public void setRemoved() {
        if (level != null && !level.isClientSide) {
            RemoteCameraRegistry.unregister(this);
        }
        super.setRemoved();
    }

    @Override
    public void onChunkUnloaded() {
        if (level != null && !level.isClientSide) {
            RemoteCameraRegistry.unregister(this);
        }
        super.onChunkUnloaded();
    }

    // eye and look in world space with the look taken between two projected points
    public double[] worldEyeAndLook() {
        try {
            Direction facing = getBlockState().getValue(RemoteCameraBlock.FACING);
            Vec3 centre = Vec3.atCenterOf(worldPosition);
            Vec3i step = facing.getNormal();
            Vec3 ahead = centre.add(step.getX(), step.getY(), step.getZ());

            Vec3 eye = com.createardunautics.core.SableSpace.toWorld(level, centre);
            Vec3 aheadWorld = com.createardunautics.core.SableSpace.toWorld(level, ahead);
            Vec3 look = aheadWorld.subtract(eye);
            if (look.lengthSqr() < 1.0E-6) {
                look = new Vec3(step.getX(), step.getY(), step.getZ());
            }
            look = look.normalize();
            Vec3 viewPoint = eye.add(look.scale(EYE_FORWARD_OFFSET));
            if (!isFinite(viewPoint) || !isFinite(look)) {
                return null;
            }
            return new double[] {viewPoint.x, viewPoint.y, viewPoint.z, look.x, look.y, look.z};
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            return null;
        }
    }

    public Anchor plotAnchor() {
        try {
            dev.ryanhcode.sable.sublevel.SubLevel craft = dev.ryanhcode.sable.Sable.HELPER.getContaining(level, worldPosition);
            if (craft == null) {
                return null;
            }
            Direction facing = getBlockState().getValue(RemoteCameraBlock.FACING);
            Vec3i step = facing.getNormal();
            Vec3 eye = Vec3.atCenterOf(worldPosition).add(step.getX() * EYE_FORWARD_OFFSET,
                    step.getY() * EYE_FORWARD_OFFSET, step.getZ() * EYE_FORWARD_OFFSET);
            return new Anchor(craft.getUniqueId(), eye, new Vec3(step.getX(), step.getY(), step.getZ()));
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            return null;
        }
    }

    /** Plot-space eye and look of a camera on a craft */
    public record Anchor(UUID craft, Vec3 eye, Vec3 look) {
    }

    private static boolean isFinite(Vec3 v) {
        return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putUUID("CamId", cameraId);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.hasUUID("CamId")) {
            cameraId = tag.getUUID("CamId");
        }
    }
}
