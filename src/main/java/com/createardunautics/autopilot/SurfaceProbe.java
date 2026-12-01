package com.createardunautics.autopilot;

import com.createardunautics.autopilot.flight.AirframeModel;
import dev.ryanhcode.sable.api.block.BlockSubLevelLiftProvider;
import dev.ryanhcode.sable.api.physics.mass.MassData;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Reads an aircraft's sails and mass out of Sable for AirframeModel on the main thread
 */
final class SurfaceProbe {

    private SurfaceProbe() {
    }

    static List<AirframeModel.Sail> sails(Collection<ServerSubLevel> bodies) {
        List<AirframeModel.Sail> out = new ArrayList<>();
        Vector3d local = new Vector3d();
        Vector3d world = new Vector3d();
        Vector3d normal = new Vector3d();
        for (ServerSubLevel body : bodies) {
            Pose3d pose = body.logicalPose();
            for (BlockSubLevelLiftProvider.LiftProviderContext ctx : body.getPlot().getLiftProviders()) {
                if (!(ctx.state().getBlock() instanceof BlockSubLevelLiftProvider sail)) {
                    continue;
                }
                BlockPos pos = ctx.pos();
                pose.transformPosition(local.set(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5), world);
                Vec3 dir = ctx.dir();
                pose.transformNormal(local.set(dir.x, dir.y, dir.z), normal);
                double length = normal.length();
                if (!(length > 1.0E-9) || !world.isFinite()) {
                    continue;
                }
                normal.div(length);
                out.add(new AirframeModel.Sail(world.x, world.y, world.z, normal.x, normal.y, normal.z,
                        sail.sable$getParallelDragScalar(), sail.sable$getLiftScalar(),
                        sail.sable$getDirectionlessDragScalar()));
            }
        }
        return out;
    }

    static AirframeModel.Frame frame(ServerSubLevel ship, Direction nose, Collection<ServerSubLevel> bodies) {
        Pose3d shipPose = ship.logicalPose();
        Vector3d fwd = shipPose.transformNormal(new Vector3d(nose.getStepX(), nose.getStepY(), nose.getStepZ()),
                new Vector3d());
        Vector3d up = shipPose.transformNormal(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
        if (!(fwd.length() > 1.0E-9) || !(up.length() > 1.0E-9)) {
            return null;
        }
        fwd.normalize();
        up.normalize();
        Vector3d right = fwd.cross(up, new Vector3d());          // so a north nose gives an east right wing
        if (!(right.length() > 1.0E-9)) {
            return null;
        }
        right.normalize();

        double mass = 0.0;
        Vector3d com = new Vector3d();
        Vector3d point = new Vector3d();
        for (ServerSubLevel body : bodies) {
            MassData data = body.getMassTracker();
            Vector3dc centre = data != null ? data.getCenterOfMass() : null;
            if (centre == null || !(data.getMass() > 0.0)) {
                continue;
            }
            body.logicalPose().transformPosition(centre, point);
            com.fma(data.getMass(), point);
            mass += data.getMass();
        }
        if (!(mass > 0.0)) {
            return null;
        }
        com.div(mass);

        Vector3d[] axes = {fwd, right, up};
        double[] inertia = new double[3];
        Vector3d axisLocal = new Vector3d();
        Vector3d turned = new Vector3d();
        for (ServerSubLevel body : bodies) {
            MassData data = body.getMassTracker();
            Vector3dc centre = data != null ? data.getCenterOfMass() : null;
            if (centre == null || !(data.getMass() > 0.0)) {
                continue;
            }
            Pose3d pose = body.logicalPose();
            pose.transformPosition(centre, point);
            point.sub(com);
            Matrix3dc tensor = data.getInertiaTensor();
            for (int i = 0; i < 3; i++) {
                pose.transformNormalInverse(axes[i], axisLocal);
                double length = axisLocal.length();
                if (length > 1.0E-9) {
                    axisLocal.div(length);
                }
                double own = axisLocal.dot(tensor.transform(axisLocal, turned));
                double along = point.dot(axes[i]);
                inertia[i] += Math.max(own, 0.0) + data.getMass() * Math.max(point.lengthSquared() - along * along, 0.0);
            }
        }
        return new AirframeModel.Frame(new double[] {fwd.x, fwd.y, fwd.z}, new double[] {right.x, right.y, right.z},
                new double[] {up.x, up.y, up.z}, new double[] {com.x, com.y, com.z}, mass, inertia);
    }
}
