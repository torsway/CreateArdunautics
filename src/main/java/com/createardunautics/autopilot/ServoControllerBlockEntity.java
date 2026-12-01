package com.createardunautics.autopilot;

import com.createardunautics.core.CrashGuard;
import com.createardunautics.core.Lang;
import com.createardunautics.core.SableSpace;
import com.simibubi.create.content.kinetics.base.GeneratingKineticBlockEntity;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.PhysicsPipeline;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintConfiguration;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintHandle;
import dev.ryanhcode.sable.api.schematic.SubLevelSchematicSerializationContext;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import dev.simulated_team.simulated.util.SimAssemblyHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/**
 * Control surface servo as a Create rotation source or a motored physics hinge
 */
public class ServoControllerBlockEntity extends GeneratingKineticBlockEntity implements BlockEntitySubLevelActor {

    // fine steps because coarse ones act as backlash and make the surfaces hunt
    private static final float MAX_SERVO_RPM = 128.0f;
    private static final float RPM_STEP = 2.0f;
    private static final double DEG_PER_RPM_TICK = 0.3;
    // more than half the smallest step or the servo hunts across angles it cannot reach
    private static final double DEADBAND_DEG = 0.35;

    private static final double HINGE_STIFFNESS = 1600.0;
    private static final double HINGE_DAMPING = 40.0;
    private static final double HINGE_MIN_INERTIA = 10.0;
    // the joint motor's positive way is against our surface sign on an arrow-aligned build
    private static final double BEARING_MOTOR_SIGN = -1.0;

    private static final String GOGGLE_INDENT = "    ";

    private UUID bound;
    private double virtualAngleDeg;
    private float appliedRpm;

    private int servoIndex = -1;
    private UUID servoOwner;
    private volatile ControlChannel assignedAxis = ControlChannel.ROLL;
    private volatile boolean reversed;

    private final double[] geoDeg = {Double.NaN, Double.NaN};
    private final double[] geoPrev = {Double.NaN, Double.NaN};
    private final double[] cmdPrev = {Double.NaN, Double.NaN};
    private final double[] geoSign = new double[2];
    private final double[] corrAcc = new double[2];
    private final double[] cmdAcc = new double[2];
    private final double[] zeroCorr = new double[2];        // degrees in the twist's convention
    // deg off the joint target read on the physics thread
    private volatile double corrJoint0;
    private volatile double corrJoint1;

    private void setCorrJoint(int side, double value) {
        if (side == 0) {
            corrJoint0 = value;
        } else {
            corrJoint1 = value;
        }
    }

    private double corrJoint(int side) {
        return side == 0 ? corrJoint0 : corrJoint1;
    }
    private final int[] corrLockout = new int[2];
    private long lastCorrNote = Long.MIN_VALUE;
    private static final double CORR_LIMIT_DEG = 35.0;
    private static final double CORR_INSANE_DEG = 70.0;
    private static final double MARKER_RADIUS = 0.5;

    private boolean bearingMode;
    private volatile double bearingTargetDeg;
    private volatile double bearingLastTargetDeg;

    // the axis's positive end first then the negative
    private final SideState[] sides = {new SideState(), new SideState()};

    private static final class SideState {
        UUID bodyId;
        BlockPos linkPos;
        boolean disabled;
        volatile RotaryConstraintHandle handle;
        volatile ServerSubLevel bodyRef;
        volatile ServerSubLevel parentRef;
        boolean detaching;
        int resolveFailTicks;
    }

    public ServoControllerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void initialize() {
        super.initialize();
        if (!hasSource() || getGeneratedSpeed() > getTheoreticalSpeed()) {
            updateGeneratedRotation();
        }
    }

    @Override
    public float getGeneratedSpeed() {
        return bearingMode ? 0.0f : appliedRpm;
    }

    @Override
    public float calculateAddedStressCapacity() {
        return 1024.0f;
    }

    @Override
    public float calculateStressApplied() {
        return 0.0f;
    }

    @Override
    protected boolean isNoisy() {
        return false;
    }

    private ControlChannel channel() {
        ControlChannel fixed = getBlockState().getBlock() instanceof ServoControllerBlock servo
                ? servo.getChannel() : ControlChannel.ROLL;
        return fixed != null ? fixed : assignedAxis;
    }

    private boolean isNumbered() {
        return getBlockState().getBlock() instanceof ServoControllerBlock servo && servo.getChannel() == null;
    }

    private void followTable(Autopilot2BlockEntity ap) {
        boolean changed = false;
        if (servoIndex < 0 || !ap.getApId().equals(servoOwner)) {
            servoIndex = ap.allocateServoIndex();
            servoOwner = ap.getApId();
            changed = true;
        }
        ap.servoHeartbeat(servoIndex);
        int[] row = ap.servoConf(servoIndex);
        ControlChannel axis = ControlChannel.values()[row[0]];
        boolean flipped = row[1] != 0;
        if (axis != assignedAxis || flipped != reversed) {
            if ((axis == ControlChannel.ROLL) != (assignedAxis == ControlChannel.ROLL)) {
                forgetHingeCalibration();          // sideSign() of the second side just changed
            }
            assignedAxis = axis;
            reversed = flipped;
            changed = true;
        }
        if (changed) {
            setChanged();
            sendData();
        }
    }

    private void forgetHingeCalibration() {
        for (int side = 0; side < 2; side++) {
            geoSign[side] = 0.0;
            zeroCorr[side] = 0.0;
            corrAcc[side] = 0.0;
            cmdAcc[side] = 0.0;
            setCorrJoint(side, 0.0);
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        if (!isNumbered()) {
            return super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        }
        tooltip.add(goggleLine(getBlockState().getBlock().getName(), ChatFormatting.WHITE));
        if (bound == null || servoIndex < 0) {
            tooltip.add(goggleLine(Lang.tr("status.link.unbound"), ChatFormatting.GRAY));
        } else {
            tooltip.add(goggleLine(Lang.tr("status.servo.id", servoIndex), ChatFormatting.GRAY));
            tooltip.add(goggleLine(Lang.tr("status.servo.axis", assignedAxis.label()), ChatFormatting.GRAY));
            if (reversed) {
                tooltip.add(goggleLine(Lang.tr("gui.ap.io.reverse"), ChatFormatting.GRAY));
            }
        }
        return true;
    }

    private static Component goggleLine(Component text, ChatFormatting color) {
        return Component.literal(GOGGLE_INDENT).append(text.copy().withStyle(color));
    }

    private Direction sideFace(int side) {
        return Direction.fromAxisAndDirection(getBlockState().getValue(ServoControllerBlock.AXIS),
                side == 0 ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE);
    }

    // opposite faces already mirror roll so pitch and yaw flip the second side
    private double sideSign(int side) {
        if (channel() == ControlChannel.ROLL) {
            return 1.0;
        }
        return side == 0 ? 1.0 : -1.0;
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide) {
            return;
        }
        Autopilot2BlockEntity ap = AutopilotRegistry.get(bound, this);
        if (ap != null && isNumbered()) {
            followTable(ap);
        }
        if (ap != null) {
            ap.servoPresent(this);
        }
        double polarity = reversed ? -1.0 : 1.0;
        double maxDefl = ap != null ? ap.maxDeflectionDeg(channel()) : 30.0;
        double target = ap != null && ap.isEngaged()
                ? Mth.clamp(ap.channelValue(channel()), -1.0, 1.0) * maxDefl * polarity
                : 0.0;

        // in the autopilot's own sign so reversal does not read as a wrong-way surface
        if (bearingMode) {
            tickBearing(target);
            if (ap != null) {
                ap.reportSurface(channel(), observedAngleDeg() * polarity);
            }
            return;
        }
        if (ap != null) {
            ap.reportSurface(channel(), virtualAngleDeg * polarity);
        }

        virtualAngleDeg += appliedRpm * DEG_PER_RPM_TICK;
        virtualAngleDeg = Mth.clamp(virtualAngleDeg, -maxDefl - 10.0, maxDefl + 10.0);
        double err = target - virtualAngleDeg;
        float desired;
        if (Math.abs(err) < DEADBAND_DEG) {
            desired = 0.0f;
        } else {
            desired = (float) Mth.clamp(err / DEG_PER_RPM_TICK, -MAX_SERVO_RPM, MAX_SERVO_RPM);
            desired = Math.round(desired / RPM_STEP) * RPM_STEP;
            if (desired == 0.0f) {
                desired = err > 0 ? RPM_STEP : -RPM_STEP;
            }
        }
        if (desired != appliedRpm) {
            appliedRpm = desired;
            updateGeneratedRotation();
        }
    }

    // bearing mode

    private void tickBearing(double target) {
        bearingLastTargetDeg = bearingTargetDeg;
        boolean changed = Math.abs(target - bearingTargetDeg) > 1.0E-4;
        bearingTargetDeg = target;

        for (int side = 0; side < 2; side++) {
            SideState state = sides[side];
            if (state.bodyId == null) {
                geoDeg[side] = Double.NaN;
                continue;
            }
            observeSide(side, state, target);
            // retry every tick while the hinge is down or the surface falls off the craft
            if (state.bodyRef == null || state.handle == null
                    || (level.getGameTime() % 10) == 0) {
                resolveSide(side, state);
            }
            if (changed && state.bodyRef != null) {
                try {
                    PhysicsPipeline pipeline = pipeline();
                    if (pipeline != null) {
                        if (state.parentRef != null) {
                            pipeline.wakeUp(state.parentRef);
                        }
                        pipeline.wakeUp(state.bodyRef);
                    }
                } catch (Throwable t) {
                    CrashGuard.rethrowIfFatal(t);
                }
            }
        }
    }

    public void surfaceBodies(java.util.Collection<ServerSubLevel> into) {
        if (!bearingMode) {
            return;
        }
        for (SideState state : sides) {
            ServerSubLevel body = state.bodyRef;
            if (body == null || state.disabled || state.handle == null || body.isRemoved()) {
                continue;
            }
            into.add(body);
            ServerSubLevel parent = state.parentRef;
            if (parent != null && !parent.isRemoved()) {
                into.add(parent);
            }
        }
    }

    private PhysicsPipeline pipeline() {
        SubLevelPhysicsSystem system = SubLevelPhysicsSystem.get(level);
        return system != null ? system.getPipeline() : null;
    }

    private void observeSide(int side, SideState state, double targetDeg) {
        ServerSubLevel body = state.bodyRef;
        ServerSubLevel parent = state.parentRef;
        if (body == null || parent == null || body.isRemoved() || parent.isRemoved() || state.handle == null) {
            geoDeg[side] = Double.NaN;
            geoPrev[side] = Double.NaN;
            return;
        }
        double twist;
        try {
            Quaterniondc qp = parent.logicalPose().orientation();
            Quaterniondc qb = body.logicalPose().orientation();
            Quaterniond rel = new Quaterniond(qp).conjugate().mul(qb);
            Direction face = sideFace(side);
            double dot = rel.x * face.getStepX() + rel.y * face.getStepY() + rel.z * face.getStepZ();
            twist = Math.toDegrees(2.0 * Math.atan2(dot, rel.w));
            while (twist > 180.0) {
                twist -= 360.0;
            }
            while (twist < -180.0) {
                twist += 360.0;
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            geoDeg[side] = Double.NaN;
            return;
        }
        if (!Double.isFinite(twist)) {
            geoDeg[side] = Double.NaN;
            return;
        }
        geoDeg[side] = twist;
        double cmdJoint = BEARING_MOTOR_SIGN * sideSign(side) * targetDeg;
        // sign from movement so a standing offset cannot fool it
        if (Double.isFinite(geoPrev[side]) && Double.isFinite(cmdPrev[side])) {
            double dGeo = twist - geoPrev[side];
            double dCmd = cmdJoint - cmdPrev[side];
            corrAcc[side] = corrAcc[side] * 0.98 + dGeo * dCmd;
            cmdAcc[side] = cmdAcc[side] * 0.98 + dCmd * dCmd;
            if (cmdAcc[side] > 60.0 && Math.abs(corrAcc[side]) > 0.4 * cmdAcc[side]) {
                double s = corrAcc[side] > 0 ? 1.0 : -1.0;
                if (s != geoSign[side]) {
                    geoSign[side] = s;
                    zeroCorr[side] = 0.0;
                }
            }
        }
        geoPrev[side] = twist;
        cmdPrev[side] = cmdJoint;
        if (geoSign[side] == 0.0) {
            setCorrJoint(side, 0.0);
            return;
        }
        if (corrLockout[side] > 0) {
            corrLockout[side]--;
            setCorrJoint(side, 0.0);
            return;
        }
        double discrepancy = twist - geoSign[side] * cmdJoint;
        if (Math.abs(discrepancy) > CORR_INSANE_DEG) {
            corrNote("servo bearing " + worldPosition.toShortString() + " side " + side
                    + String.format(java.util.Locale.ROOT, ": surface is %.0f° from its command — not correcting", discrepancy));
            setCorrJoint(side, 0.0);
            return;
        }
        // discrepancy already nets out the correction so it is integrated not low-passed
        zeroCorr[side] += discrepancy * 0.05;                             // about a 1 s time constant
        if (Math.abs(zeroCorr[side]) >= CORR_LIMIT_DEG) {
            corrNote("servo bearing " + worldPosition.toShortString() + " side " + side
                    + " zero correction ran away — reset");
            zeroCorr[side] = 0.0;
            geoSign[side] = 0.0;
            corrAcc[side] = 0.0;
            cmdAcc[side] = 0.0;
            corrLockout[side] = 200;
            setCorrJoint(side, 0.0);
            return;
        }
        setCorrJoint(side, geoSign[side] * zeroCorr[side]);
    }

    private void corrNote(String text) {
        long now = level != null ? level.getGameTime() : 0L;
        if (now - lastCorrNote > 200L) {
            lastCorrNote = now;
            CrashGuard.note(text);
        }
    }

    public double observedAngleDeg() {
        if (!bearingMode) {
            return virtualAngleDeg;
        }
        double sum = 0.0;
        int n = 0;
        for (int side = 0; side < 2; side++) {
            if (Double.isFinite(geoDeg[side]) && geoSign[side] != 0.0) {
                sum += geoDeg[side] * geoSign[side] * BEARING_MOTOR_SIGN * sideSign(side);
                n++;
            }
        }
        return n > 0 ? sum / n : Double.NaN;
    }

    private void resolveSide(int side, SideState state) {
        try {
            if (state.handle != null && !state.handle.isValid()) {
                state.handle = null;
            }
            SubLevel body = SubLevelContainer.getContainer(level).getSubLevel(state.bodyId);
            // a copy may still name the original craft's surface whose marker names another servo
            if (body instanceof ServerSubLevel serverBody && !serverBody.isRemoved() && !borrowedFromAnotherCopy(state)) {
                state.bodyRef = serverBody;
                state.parentRef = containingSubLevel();
                state.resolveFailTicks = 0;
                if (state.handle == null) {
                    attachConstraint(side, state);
                }
                return;
            }
            if (adoptNearbyLink(side, state)) {
                return;
            }
            state.bodyRef = null;
            // bodies stream in late on load so forget only after 5 min and never disassemble
            if (++state.resolveFailTicks > 6000) {
                clearSide(state);
                setChanged();
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
        }
    }

    private boolean adoptNearbyLink(int side, SideState state) {
        Direction face = sideFace(side);
        ServerSubLevel own = containingSubLevel();
        Vec3 here = SableSpace.toWorld(level, Vec3.atCenterOf(worldPosition));
        ServoLinkBlockEntity found = null;
        ServerSubLevel foundBody = null;
        double nearest = MARKER_RADIUS * MARKER_RADIUS;
        for (ServoLinkBlockEntity link : ServoLinkBlockEntity.live()) {
            if (link.isRemoved() || link.getLevel() != level || link.getSide() != face
                    || !(Sable.HELPER.getContaining(level, link.getBlockPos()) instanceof ServerSubLevel body)
                    || body.isRemoved() || body == own) {
                continue;
            }
            double distance = SableSpace.toWorld(level, Vec3.atCenterOf(link.getBlockPos())).distanceToSqr(here);
            if (distance < nearest) {
                nearest = distance;
                found = link;
                foundBody = body;
            }
        }
        if (found == null) {
            return false;
        }
        if (state.handle != null) {
            try {
                state.handle.remove();
            } catch (Throwable t) {
                CrashGuard.rethrowIfFatal(t);
            }
            state.handle = null;
        }
        state.bodyId = foundBody.getUniqueId();
        state.linkPos = found.getBlockPos();
        state.bodyRef = foundBody;
        state.parentRef = own;
        state.resolveFailTicks = 0;
        found.setParent(worldPosition, face);
        attachConstraint(side, state);
        setChanged();
        CrashGuard.note("servo bearing " + worldPosition.toShortString() + " side " + face.getSerializedName()
                + " took up the surface standing on it");
        return true;
    }

    private boolean underUs(BlockPos linkPos) {
        Vec3 here = SableSpace.toWorld(level, Vec3.atCenterOf(worldPosition));
        return SableSpace.toWorld(level, Vec3.atCenterOf(linkPos)).distanceToSqr(here) < MARKER_RADIUS * MARKER_RADIUS;
    }

    // an unloaded marker is unknown not stolen so no chunk is loaded for it
    private boolean borrowedFromAnotherCopy(SideState state) {
        if (state.linkPos == null || level == null || !level.hasChunkAt(state.linkPos)) {
            return false;
        }
        return level.getBlockEntity(state.linkPos) instanceof ServoLinkBlockEntity link
                && link.getParentPos() != null
                && !link.getParentPos().equals(worldPosition);
    }

    public void linkReport(Direction side, BlockPos livePos, ServerSubLevel liveBody) {
        if (!bearingMode || liveBody == null || liveBody.isRemoved()) {
            return;
        }
        int idx = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 0 : 1;
        SideState state = sides[idx];
        boolean moved = !livePos.equals(state.linkPos);
        boolean rebodied = !liveBody.getUniqueId().equals(state.bodyId);
        if ((moved || rebodied) && !underUs(livePos)) {
            // a copy's marker still naming us is left to the copy's own servo
            return;
        }
        if (moved || rebodied) {
            if (state.handle != null) {
                try {
                    state.handle.remove();
                } catch (Throwable t) {
                    CrashGuard.rethrowIfFatal(t);
                }
                state.handle = null;
            }
            state.linkPos = livePos;
            state.bodyId = liveBody.getUniqueId();
            setChanged();
            CrashGuard.note("servo bearing " + worldPosition.toShortString() + " side "
                    + side.getSerializedName() + " re-linked (moved=" + moved + ", rebodied=" + rebodied + ")");
        }
        state.bodyRef = liveBody;
        state.resolveFailTicks = 0;
        if (state.handle == null || !state.handle.isValid()) {
            state.parentRef = containingSubLevel();
            attachConstraint(idx, state);
        }
    }

    private ServerSubLevel containingSubLevel() {
        try {
            return Sable.HELPER.getContaining(level, worldPosition) instanceof ServerSubLevel sub ? sub : null;
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            return null;
        }
    }

    private void attachConstraint(int side, SideState state) {
        if (state.bodyRef == null || state.linkPos == null) {
            return;
        }
        Direction face = sideFace(side);
        ServerSubLevel parent = state.parentRef;
        if (parent == state.bodyRef) {
            return;
        }
        PhysicsPipeline pipeline = pipeline();
        if (pipeline == null) {
            return;
        }
        Vec3 anchor1 = Vec3.atCenterOf(worldPosition.relative(face));
        Vec3 anchor2 = Vec3.atCenterOf(state.linkPos.relative(face));
        Vector3d normal = new Vector3d(face.getStepX(), face.getStepY(), face.getStepZ());
        Vector3d pos2 = new Vector3d(anchor2.x, anchor2.y, anchor2.z)
                .sub(new Vector3d(normal).mul(0.001));
        RotaryConstraintConfiguration config = new RotaryConstraintConfiguration(
                new Vector3d(anchor1.x, anchor1.y, anchor1.z), pos2, normal, new Vector3d(normal));
        state.handle = pipeline.addConstraint(parent, state.bodyRef, config);
    }

    // Sets the hinge motor each substep on the physics thread so no world access
    public void bearingPhysicsTick(Direction side, ServerSubLevel body) {
        try {
            int idx = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 0 : 1;
            SideState state = sides[idx];
            RotaryConstraintHandle handle = state.handle;
            if (handle == null) {
                return;
            }
            if (!handle.isValid()) {
                state.handle = null;
                return;
            }
            SubLevelPhysicsSystem system = SubLevelPhysicsSystem.get(level);
            double partial = system != null ? system.getPartialPhysicsTick() : 1.0;
            double base = bearingLastTargetDeg + (bearingTargetDeg - bearingLastTargetDeg) * partial;
            double goal = Math.toRadians(BEARING_MOTOR_SIGN * sideSign(idx) * base - corrJoint(idx));

            Vector3d axis = new Vector3d(side.getStepX(), side.getStepY(), side.getStepZ());
            Vector3d temp = new Vector3d();
            double inertiaBody = project(body, axis, temp);
            ServerSubLevel parent = state.parentRef;
            double inertia;
            if (parent != null) {
                inertia = Math.max(HINGE_MIN_INERTIA, Math.max(project(parent, axis, temp), inertiaBody));
            } else {
                inertia = Math.max(HINGE_MIN_INERTIA, inertiaBody);
            }
            if (!Double.isFinite(goal) || !Double.isFinite(inertia)) {
                return;
            }
            handle.setMotor(RotaryConstraintHandle.DEFAULT_AXIS, goal,
                    HINGE_STIFFNESS * inertia, HINGE_DAMPING * inertia, false, 0.0);
            handle.setContactsEnabled(false);
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            int idx = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 0 : 1;
            sides[idx].handle = null;
            CrashGuard.report("servo bearing motor", "-", t);
        }
    }

    private static double project(ServerSubLevel body, Vector3d axis, Vector3d temp) {
        try {
            return body.getMassTracker().getInertiaTensor().transform(axis, temp).dot(axis);
        } catch (Throwable t) {
            return HINGE_MIN_INERTIA;
        }
    }

    public void toggleMode(Player player) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        if (bearingMode) {
            for (int side = 0; side < 2; side++) {
                disassembleSide(side);
            }
            bearingMode = false;
            appliedRpm = 0;
            setChanged();
            player.displayClientMessage(Lang.tr("msg.servo.mode_servo"), true);
            return;
        }
        detachKinetics();
        appliedRpm = 0;
        int assembled = 0;
        StringBuilder problems = new StringBuilder();
        for (int side = 0; side < 2; side++) {
            SideState state = sides[side];
            if (state.disabled) {
                continue;
            }
            String error = assembleSide(serverLevel, side, state);
            if (error == null && state.bodyId != null) {
                assembled++;
            } else if (error != null) {
                problems.append(" [").append(sideFace(side).getSerializedName()).append(": ").append(error).append("]");
            }
        }
        if (assembled > 0) {
            bearingMode = true;
            bearingTargetDeg = 0;
            bearingLastTargetDeg = 0;
            setChanged();
            attachKinetics();
            player.displayClientMessage(
                    Lang.tr("msg.servo.mode_bearing", assembled, problems.toString()), true);
        } else {
            attachKinetics();
            player.displayClientMessage(Lang.tr("msg.servo.bearing_failed", problems.toString()), true);
        }
    }

    // null when done or nothing to assemble otherwise the error text
    private String assembleSide(ServerLevel serverLevel, int side, SideState state) {
        Direction face = sideFace(side);
        BlockPos toAssemble = worldPosition.relative(face);
        if (serverLevel.getBlockState(toAssemble).isAir()) {
            return null;
        }
        try {
            SimAssemblyHelper.AssemblyResult result =
                    SimAssemblyHelper.assembleFromSingleBlock(serverLevel, worldPosition, toAssemble, false, false);
            if (result == null || !(result.subLevel() instanceof ServerSubLevel body)) {
                return null;
            }
            BlockPos linkPos = worldPosition.offset(result.offset());
            serverLevel.setBlockAndUpdate(linkPos, com.createardunautics.CreateArdunautics.AP_SERVO_LINK.get()
                    .defaultBlockState().setValue(ServoLinkBlock.FACING, face));
            if (serverLevel.getBlockEntity(linkPos) instanceof ServoLinkBlockEntity link) {
                link.setParent(worldPosition, face);
            }
            state.bodyId = body.getUniqueId();
            state.linkPos = linkPos;
            state.bodyRef = body;
            state.parentRef = containingSubLevel();
            state.resolveFailTicks = 0;
            attachConstraint(side, state);
            return null;
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        }
    }

    private void disassembleSide(int side) {
        SideState state = sides[side];
        if (state.bodyId == null) {
            return;
        }
        state.detaching = true;
        try {
            if (state.handle != null) {
                try {
                    state.handle.remove();
                } catch (Throwable t) {
                    CrashGuard.rethrowIfFatal(t);
                }
                state.handle = null;
            }
            SubLevel body = SubLevelContainer.getContainer(level).getSubLevel(state.bodyId);
            if (state.linkPos != null) {
                level.setBlock(state.linkPos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            }
            if (body != null && !body.isRemoved() && state.linkPos != null
                    && !java.util.Objects.equals(body, Sable.HELPER.getContaining(level, worldPosition))) {
                SimAssemblyHelper.disassembleSubLevel(level, body, state.linkPos, worldPosition,
                        Rotation.NONE, true);
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("servo bearing disassemble", "-", t);
        } finally {
            clearSide(state);
            state.detaching = false;
            setChanged();
        }
    }

    private void clearSide(SideState state) {
        state.bodyId = null;
        state.linkPos = null;
        state.bodyRef = null;
        state.parentRef = null;
        state.handle = null;
        state.resolveFailTicks = 0;
    }

    public void onLinkLost(Direction side, BlockPos linkPos) {
        int idx = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 0 : 1;
        SideState state = sides[idx];
        if (state.detaching || state.bodyId == null || !linkPos.equals(state.linkPos)) {
            return;                                        // detaching ourselves or a copy's marker still naming us
        }
        if (state.handle != null) {
            try {
                state.handle.remove();
            } catch (Throwable t) {
                CrashGuard.rethrowIfFatal(t);
            }
        }
        clearSide(state);
        setChanged();
    }

    public void toggleSide(Player player, Vec3 hitLocation) {
        Direction.Axis axis = getBlockState().getValue(ServoControllerBlock.AXIS);
        Vec3 center = Vec3.atCenterOf(worldPosition);
        double along = switch (axis) {
            case X -> hitLocation.x - center.x;
            case Y -> hitLocation.y - center.y;
            default -> hitLocation.z - center.z;
        };
        int side = along >= 0 ? 0 : 1;
        SideState state = sides[side];
        if (state.disabled) {
            state.disabled = false;
            player.displayClientMessage(
                    Lang.tr("msg.servo.side_on", sideFace(side).getSerializedName()), true);
        } else {
            if (state.bodyId != null) {
                disassembleSide(side);
            }
            state.disabled = true;
            player.displayClientMessage(
                    Lang.tr("msg.servo.side_off", sideFace(side).getSerializedName()), true);
        }
        setChanged();
    }

    @Override
    public @org.jetbrains.annotations.Nullable Iterable<SubLevel> sable$getConnectionDependencies() {
        List<SubLevel> deps = null;
        for (SideState state : sides) {
            if (state.bodyRef != null && !state.bodyRef.isRemoved()) {
                if (deps == null) {
                    deps = new ArrayList<>(2);
                }
                deps.add(state.bodyRef);
            }
        }
        return deps;
    }

    @Override
    public void remove() {
        if (level != null && !level.isClientSide && bearingMode) {
            for (int side = 0; side < 2; side++) {
                SideState state = sides[side];
                if (state.handle != null) {
                    try {
                        state.handle.remove();
                    } catch (Throwable t) {
                        CrashGuard.rethrowIfFatal(t);
                    }
                    state.handle = null;
                }
            }
        }
        super.remove();
    }

    public boolean isBearingMode() {
        return bearingMode;
    }

    public void setBound(UUID id) {
        bound = id;
        setChanged();
    }

    public void recenter() {
        virtualAngleDeg = 0.0;
        setChanged();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        if (bound != null) {
            tag.putUUID("ApBound", bound);
        }
        tag.putInt("ServoIndex", servoIndex);
        if (servoOwner != null) {
            tag.putUUID("ServoOwner", servoOwner);
        }
        tag.putInt("ServoAxis", assignedAxis.ordinal());
        tag.putBoolean("ServoReversed", reversed);
        tag.putDouble("ServoAngle", virtualAngleDeg);
        tag.putFloat("ServoRpm", appliedRpm);
        tag.putBoolean("BearingMode", bearingMode);
        // a print gives bodies new ids and plots so a side goes in the print's terms or not at all
        SubLevelSchematicSerializationContext print = clientPacket ? null
                : SubLevelSchematicSerializationContext.getCurrentContext();
        boolean printing = print != null && print.getType() == SubLevelSchematicSerializationContext.Type.SAVE;
        for (int side = 0; side < 2; side++) {
            SideState state = sides[side];
            CompoundTag s = new CompoundTag();
            if (printing) {
                SubLevelSchematicSerializationContext.SchematicMapping mapping =
                        state.bodyId != null ? print.getMapping(state.bodyId) : null;
                if (mapping != null) {
                    s.putUUID("PrintBody", mapping.newUUID());
                    if (state.linkPos != null) {
                        s.put("PrintLink", NbtUtils.writeBlockPos(mapping.transform().apply(state.linkPos)));
                    }
                }
            } else {
                if (state.bodyId != null) {
                    s.putUUID("Body", state.bodyId);
                }
                if (state.linkPos != null) {
                    s.put("Link", NbtUtils.writeBlockPos(state.linkPos));
                }
            }
            s.putBoolean("Disabled", state.disabled);
            tag.put("Side" + side, s);
        }
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        bound = tag.hasUUID("ApBound") ? tag.getUUID("ApBound") : null;
        servoIndex = tag.contains("ServoIndex") ? tag.getInt("ServoIndex") : -1;
        servoOwner = tag.hasUUID("ServoOwner") ? tag.getUUID("ServoOwner") : null;
        assignedAxis = tag.contains("ServoAxis") ? ControlChannel.values()[tag.getInt("ServoAxis")] : ControlChannel.ROLL;
        reversed = tag.getBoolean("ServoReversed");
        virtualAngleDeg = tag.getDouble("ServoAngle");
        appliedRpm = tag.getFloat("ServoRpm");
        bearingMode = tag.getBoolean("BearingMode");
        SubLevelSchematicSerializationContext print = clientPacket ? null
                : SubLevelSchematicSerializationContext.getCurrentContext();
        boolean placing = print != null && print.getType() == SubLevelSchematicSerializationContext.Type.PLACE;
        for (int side = 0; side < 2; side++) {
            SideState state = sides[side];
            CompoundTag s = tag.getCompound("Side" + side);
            if (s.hasUUID("PrintBody")) {
                SubLevelSchematicSerializationContext.SchematicMapping mapping =
                        placing ? print.getMapping(s.getUUID("PrintBody")) : null;
                // unmapped the id names nothing and the side takes up the surface standing on it
                state.bodyId = mapping != null ? mapping.newUUID() : s.getUUID("PrintBody");
                state.linkPos = mapping == null ? null
                        : NbtUtils.readBlockPos(s, "PrintLink").map(pos -> mapping.transform().apply(pos)).orElse(null);
            } else {
                state.bodyId = s.hasUUID("Body") ? s.getUUID("Body") : null;
                state.linkPos = NbtUtils.readBlockPos(s, "Link").orElse(null);
            }
            state.disabled = s.getBoolean("Disabled");
            state.handle = null;
            state.bodyRef = null;
        }
    }
}
