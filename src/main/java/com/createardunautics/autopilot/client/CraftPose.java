package com.createardunautics.autopilot.client;

import com.createardunautics.autopilot.Autopilot2Block;
import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Where the craft under an autopilot block is drawn this frame with the flight core's axes and signs
 */

record CraftPose(double roll, double pitch, double yaw, double x, double y, double z) {

    @Nullable
    static CraftPose of(Minecraft mc, BlockPos block, float partialTick) {
        try {
            return read(mc, block, partialTick);
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CrashGuard.report("autopilot craft pose", block, throwable);
            return null;
        }
    }

    @Nullable
    private static CraftPose read(Minecraft mc, BlockPos block, float partialTick) {
        if (mc.level == null || !(Sable.HELPER.getContaining(mc.level, block) instanceof ClientSubLevel ship)
                || ship.isRemoved()) {
            return null;
        }
        BlockState state = mc.level.getBlockState(block);
        if (!state.hasProperty(Autopilot2Block.FACING)) {
            return null;
        }
        Direction nose = state.getValue(Autopilot2Block.FACING);
        Pose3dc pose = ship.renderPose(partialTick);
        Vec3 f = pose.transformNormal(new Vec3(nose.getStepX(), nose.getStepY(), nose.getStepZ()));
        Vec3 u = pose.transformNormal(new Vec3(0.0, 1.0, 0.0));
        Vec3 at = pose.transformPosition(Vec3.atCenterOf(block));
        if (!finite(f) || !finite(u) || !finite(at) || f.lengthSqr() < 1.0E-8 || u.lengthSqr() < 1.0E-8) {
            return null;
        }
        f = f.normalize();
        u = u.normalize();
        double rightY = f.z * u.x - f.x * u.z;
        return new CraftPose(Math.atan2(-rightY, u.y), Math.asin(Mth.clamp(f.y, -1.0, 1.0)),
                Math.atan2(f.x, -f.z), at.x, at.y, at.z);
    }

    private static boolean finite(Vec3 v) {
        return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }
}
