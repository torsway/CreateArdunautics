package com.createardunautics.autopilot;

import com.createardunautics.autopilot.flight.ApMode;
import com.createardunautics.autopilot.flight.FlightCore;
import com.createardunautics.autopilot.flight.FlightGains;
import com.createardunautics.autopilot.flight.FlightInput;
import com.createardunautics.autopilot.flight.FlightOutput;
import com.createardunautics.autopilot.flight.FlightSnapshot;
import com.createardunautics.core.Lang;
import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * BlockPilot block entity stepping its FlightCore once a tick from the physics snapshot
 */
public class Autopilot2BlockEntity extends BlockEntity implements BlockEntitySubLevelActor {

    public static final int IO_IN_ENGAGE = 0;
    public static final int IO_IN_MODE = 1;
    public static final int IO_OUT_DROP = 0;
    public static final int IO_OUT_GYRO_ROLL = 1;
    public static final int IO_OUT_GYRO_PITCH = 2;
    public static final int IO_OUT_KEY = 3;

    // m as the plan's default point radius
    private static final double GUIDED_RADIUS = 12.0;

    private UUID apId = UUID.randomUUID();
    private VehicleType vehicle;

    private List<FlightInput.Waypoint> waypoints = List.of();
    private List<FlightInput.Waypoint> routePoints = List.of();
    private List<List<FlightInput.Waypoint>> routeRows = FlightInput.rows(List.of());
    private FlightInput.Runway runway;
    private double maxPitchDeg = 25.0, maxRollDeg = 30.0, maxYawDeg = 20.0;
    // 0 none 1 static 2 dynamic 3 dynamic pitch with static roll
    private int gyroMode;
    private int gyroRollStatic = 15;
    private int gyroPitchStatic = 15;
    // factor on the FBWB climb rate the terminal's keys ask for
    private double stabClimbFactor = 1.0;
    private static final double FBWA_ROLL_DEFAULT = 45.0, FBWA_UP_DEFAULT = 20.0, FBWA_DOWN_DEFAULT = 25.0;
    private double fbwaRollDeg = FBWA_ROLL_DEFAULT, fbwaPitchUpDeg = FBWA_UP_DEFAULT,
            fbwaPitchDownDeg = FBWA_DOWN_DEFAULT;
    // m and 0 means the height it starts at
    private double tuneAlt = 0.0;
    private long gyroPolled = Long.MIN_VALUE;
    private boolean verifyOnlyRequest;
    private final double[] surfacePhys = {Double.NaN, Double.NaN, Double.NaN};
    private final long[] surfacePhysTime = new long[3];

    public void reportSurface(ControlChannel channel, double degrees) {
        int i = channel == ControlChannel.ROLL ? 0 : channel == ControlChannel.PITCH ? 1
                : channel == ControlChannel.YAW ? 2 : -1;
        if (i >= 0 && level != null) {
            surfacePhys[i] = degrees;
            surfacePhysTime[i] = level.getGameTime();
        }
    }

    private double surfacePhysFresh(int i, long now) {
        return now - surfacePhysTime[i] <= 2 ? surfacePhys[i] : Double.NaN;
    }

    public boolean gyroCommandable() {
        boolean emitter = level != null && level.getGameTime() - gyroPolled <= 40;
        // static levels are the player's to set and the autopilot leaves them
        return emitter && (gyroMode == FlightInput.GYRO_DYNAMIC
                || gyroMode == FlightInput.GYRO_DYN_PITCH);
    }
    private volatile int outGyroRoll = 15;
    private volatile int outGyroPitch = 15;
    private double cruiseSet;                  // 0 = auto
    private double approachDist = 400.0;
    private double takeoffClimb = 30.0;
    private double dropRadius = 30.0;
    private boolean oneWay;
    private double groundClearance = 20.0;
    private boolean allowReattack = true;
    private boolean allowGoAround = true;
    private double reattackDist = 60.0;
    private double attackSpeed;                // 0 = auto
    private double diveAngleDeg;               // 0 = auto
    private int endAction = FlightInput.END_CYCLE;
    private double loiterRadius = 120.0;
    private boolean keepLoaded;
    private ApMode mode = ApMode.OFF;
    private FlightInput.Waypoint guidedTarget;
    private CompoundTag gainsTag;

    // io table index to isOutput function and argument
    private final Map<Integer, int[]> ioConfig = new LinkedHashMap<>();
    private int nextIoIndex = 1;

    // servo table index to ControlChannel ordinal and reversed
    private final Map<Integer, int[]> servoConfig = new LinkedHashMap<>();
    private int nextServoIndex = 1;
    private final Map<Integer, Long> servoSeen = new ConcurrentHashMap<>();

    private static final class IoInState {
        boolean on;
        long time;
    }

    private final Map<Integer, IoInState> engageInputs = new ConcurrentHashMap<>();
    private final Map<Integer, Boolean> modeInputLast = new ConcurrentHashMap<>();
    private int[] pilotKeys = new int[0];
    private Boolean engageLevelPrev;
    private final Map<Integer, Long> ioSeen = new ConcurrentHashMap<>();
    private int dropHoldTicks;
    private final Map<Integer, Integer> ioPulses = new ConcurrentHashMap<>();

    private int pilotClimb, pilotTurn, pilotThrottle;
    private long pilotInputTime = Long.MIN_VALUE;

    private final FlightCore core = new FlightCore();
    private ApMode pendingMode;                // mode the step was computed for
    private boolean gainsDelivered;
    private static long lastSlowStepLog;

    // shared with Sable's physics thread
    private volatile FlightSnapshot physSnapshot;
    private volatile ServerSubLevel shipRef;
    private volatile long mainGameTime;
    private volatile double worldX, worldY, worldZ;
    private boolean worldPosValid;
    private boolean shipTicketHeld;

    private double terrainFloorY = Double.NaN;
    private int floorMissTicks;

    private volatile double outAileron, outElevator, outRudder, outThrottle;
    private volatile boolean liveDropActive;
    private long lastApplyTime = Long.MIN_VALUE;
    private Component livePhase = Component.empty();
    private Component liveStatus = Component.empty();
    private int liveWpIndex;
    private double liveSpeed, liveAlt, liveDist, liveDistRunway = -1;
    private boolean liveTunedRates, liveTunedSpeed, liveHasShip, liveNeedRetune, liveLiftExcess;

    public Autopilot2BlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public UUID getApId() {
        return apId;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) {
            AutopilotRegistry.register(this);
        }
    }

    @Override
    public void setRemoved() {
        if (level != null && !level.isClientSide) {
            AutopilotRegistry.unregister(this);
            if (shipTicketHeld && shipRef != null && level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                ApShipKeeper.releaseShip(serverLevel, shipRef, apId);
                shipTicketHeld = false;
            }
        }
        super.setRemoved();
    }

    @Override
    public void onChunkUnloaded() {
        if (level != null && !level.isClientSide) {
            AutopilotRegistry.unregister(this);
        }
        super.onChunkUnloaded();
    }

    // Sable physics hook on its own thread so it only takes a snapshot

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        try {
            shipRef = subLevel;
            Pose3d pose = subLevel.logicalPose();
            Quaterniond q = pose.orientation();
            Vector3d lin = handle.getLinearVelocity(new Vector3d());
            Vector3d ang = handle.getAngularVelocity(new Vector3d());
            Direction facing = getBlockState().getValue(Autopilot2Block.FACING);
            // pressure as the game has it and never a formula of ours
            net.minecraft.world.level.Level world = subLevel.getLevel();
            double pressure = WorldAero.pressure(world, worldX, worldY, worldZ);
            double pressureAbove = WorldAero.pressure(world, worldX, worldY + FlightSnapshot.PRESSURE_STEP, worldZ);
            physSnapshot = new FlightSnapshot(
                    worldX, worldY, worldZ,
                    q.x, q.y, q.z, q.w,
                    lin.x, lin.y, lin.z,
                    ang.x, ang.y, ang.z,
                    facing.getStepX(), facing.getStepY(), facing.getStepZ(),
                    mainGameTime, pressure, pressureAbove, WorldAero.law());
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("autopilot physics snapshot", "-", t);
        }
    }

    public static void serverTick(net.minecraft.world.level.Level level, BlockPos pos, BlockState state,
            Autopilot2BlockEntity be) {
        be.tickServer();
    }

    private void tickServer() {
        long now = level.getGameTime();
        mainGameTime = now;
        WorldAero.refresh(now);
        updateWorldPos();
        tickEngageInputs(now);
        if (mode != ApMode.AUTOTUNE) {
            verifyOnlyRequest = false;
        }

        FlightSnapshot snap = physSnapshot;
        boolean fresh = snap != null && now - snap.gameTime() <= 3;
        liveHasShip = fresh;

        if (fresh && (now % 10) == 0) {
            sampleTerrain(snap);
        }
        if ((now % 20) == 0) {
            tickAutonomy(snap, fresh);
        }

        if (groundCheck(snap, fresh, now)) {
            // the check has the surfaces and the flight step starts when it is done
        } else if (mode != ApMode.OFF && fresh) {
            CompoundTag tagToDeliver = null;
            if (!gainsDelivered) {
                tagToDeliver = gainsTag != null ? gainsTag.copy() : new CompoundTag();
                gainsDelivered = true;
            }
            FlightInput input = new FlightInput(snap, mode, routePoints, runway,
                    new FlightInput.Limits(Math.toRadians(maxPitchDeg), Math.toRadians(maxRollDeg),
                            Math.toRadians(maxYawDeg)),
                    cruiseSet, tagToDeliver, now,
                    approachDist, takeoffClimb, dropRadius, oneWay, terrainFloorY,
                    allowReattack, reattackDist, attackSpeed, diveAngleDeg,
                    endAction, loiterRadius,
                    pilotInputFresh() ? pilotClimb : 0, pilotInputFresh() ? pilotTurn : 0,
                    pilotInputFresh() ? pilotThrottle : 0,
                    Math.toRadians(fbwaRollDeg), Math.toRadians(fbwaPitchUpDeg), Math.toRadians(fbwaPitchDownDeg),
                    gyroMode, gyroRollStatic, gyroPitchStatic, stabClimbFactor, tuneAlt,
                    gyroCommandable(), verifyOnlyRequest, allowGoAround, routeRows, guidedTarget);
            pendingMode = mode;
            // inline on purpose so every tick gets exactly one step
            long t0 = System.nanoTime();
            FlightOutput result = core.step(input);
            apply(result, now);
            long spentUs = (System.nanoTime() - t0) / 1000L;
            if (spentUs > 3000L) {
                slowStepWarning(spentUs, now);
            }
            recordTelemetry(result, now);
            drainTuneNotes();
        } else if (mode == ApMode.OFF || !fresh) {
            outAileron = 0;
            outElevator = 0;
            outRudder = 0;
            outThrottle = 0;
            liveDropActive = false;
            liveStatus = Component.empty();
            if (mode != ApMode.OFF && !fresh) {
                livePhase = Lang.tr("phase.no_physics");
            } else if (mode == ApMode.OFF) {
                livePhase = Component.empty();
            }
        }

        // hold the drop 2 s past the last step inside the radius so a fast pass still releases
        if (liveDropActive) {
            dropHoldTicks = 40;
        } else if (dropHoldTicks > 0) {
            dropHoldTicks--;
        }
        ioPulses.replaceAll((index, ticks) -> ticks - 1);
        ioPulses.values().removeIf(ticks -> ticks <= 0);
    }

    // ticks
    private static final int CHECK_SETTLE = 6, CHECK_HOLD = 10, CHECK_REST = 6;
    // share of the full command
    private static final double CHECK_TRAVEL = 0.5;
    private final java.util.Map<ServoControllerBlockEntity, Long> servosPresent = new java.util.WeakHashMap<>();
    private ApMode modeBefore = ApMode.OFF;
    private int checkTick = -1;
    private java.util.Set<ServerSubLevel> checkBodies;
    private com.createardunautics.autopilot.flight.AirframeModel.Frame checkFrame;
    private java.util.List<com.createardunautics.autopilot.flight.AirframeModel.Sail> checkNeutral;
    private final java.util.List<java.util.List<com.createardunautics.autopilot.flight.AirframeModel.Sail>> checkMoved =
            new java.util.ArrayList<>();

    public void servoPresent(ServoControllerBlockEntity servo) {
        servosPresent.put(servo, level != null ? level.getGameTime() : 0L);
    }

    // true while the check holds the surfaces
    private boolean groundCheck(FlightSnapshot snap, boolean fresh, long now) {
        boolean engaging = mode != ApMode.OFF && modeBefore == ApMode.OFF;
        modeBefore = mode;
        try {
            if (checkTick < 0) {
                if (!engaging || !fresh || snap == null || !standingStill(snap)) {
                    return false;
                }
                ServerSubLevel ship = shipRef;
                if (ship == null || ship.isRemoved()) {
                    return false;
                }
                java.util.Set<ServerSubLevel> bodies = new java.util.LinkedHashSet<>();
                bodies.add(ship);
                for (java.util.Map.Entry<ServoControllerBlockEntity, Long> entry : servosPresent.entrySet()) {
                    ServoControllerBlockEntity servo = entry.getKey();
                    if (servo != null && !servo.isRemoved() && now - entry.getValue() <= 40) {
                        servo.surfaceBodies(bodies);
                    }
                }
                if (bodies.size() < 2) {
                    return false;                          // no surface on a hinge of ours so nothing to look at
                }
                checkBodies = bodies;
                checkMoved.clear();
                checkNeutral = null;
                checkFrame = null;
                checkTick = 0;
            }
            if (mode == ApMode.OFF || !fresh || snap == null || !standingStill(snap)) {
                checkTick = -1;
                checkBodies = null;
                return false;
            }
            int tick = checkTick++;
            int cycle = CHECK_HOLD + CHECK_REST;
            int channel = tick < CHECK_SETTLE ? -1 : (tick - CHECK_SETTLE) / cycle;
            int within = tick < CHECK_SETTLE ? 0 : (tick - CHECK_SETTLE) % cycle;
            boolean held = channel >= 0 && channel < 3 && within < CHECK_HOLD;
            outAileron = held && channel == 0 ? CHECK_TRAVEL : 0.0;
            outElevator = held && channel == 1 ? CHECK_TRAVEL : 0.0;
            outRudder = held && channel == 2 ? CHECK_TRAVEL : 0.0;
            outThrottle = 0.0;
            lastApplyTime = now;
            livePhase = Lang.tr("phase.axis_check");
            liveStatus = Component.empty();
            if (tick == CHECK_SETTLE - 1) {
                checkNeutral = SurfaceProbe.sails(checkBodies);
                checkFrame = SurfaceProbe.frame(shipRef, getBlockState().getValue(Autopilot2Block.FACING), checkBodies);
            } else if (held && within == CHECK_HOLD - 1) {
                checkMoved.add(SurfaceProbe.sails(checkBodies));
            }
            if (channel < 3) {
                return true;
            }
            if (checkFrame != null && checkNeutral != null && !checkNeutral.isEmpty() && checkMoved.size() == 3) {
                core.groundCheck(com.createardunautics.autopilot.flight.AirframeModel.assess(
                        checkFrame, checkNeutral, checkMoved, CHECK_TRAVEL, WorldAero.law()));
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("autopilot ground check", mode, t);
        }
        checkTick = -1;
        checkBodies = null;
        checkNeutral = null;
        checkMoved.clear();
        return false;
    }

    private static boolean standingStill(FlightSnapshot snap) {
        double v2 = snap.velX() * snap.velX() + snap.velY() * snap.velY() + snap.velZ() * snap.velZ();
        double w2 = snap.angX() * snap.angX() + snap.angY() * snap.angY() + snap.angZ() * snap.angZ();
        return v2 < 1.0 && w2 < 0.04;
    }

    private void tickAutonomy(FlightSnapshot snap, boolean fresh) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
            return;
        }
        ServerSubLevel ship = shipRef;
        // also held while off with an input or keepLoaded or no lever or terminal reaches it
        boolean wantHold = (mode != ApMode.OFF || hasIoInput() || keepLoaded)
                && ship != null && !ship.isRemoved();
        if (wantHold) {
            ApShipKeeper.holdShip(serverLevel, ship, apId);
            shipTicketHeld = true;
        } else if (shipTicketHeld && ship != null) {
            ApShipKeeper.releaseShip(serverLevel, ship, apId);
            shipTicketHeld = false;
        }
        if (mode != ApMode.OFF && fresh && snap != null) {
            ApShipKeeper.loadAhead(serverLevel, worldX, worldZ);
            ApShipKeeper.loadAhead(serverLevel, worldX + snap.velX() * 5.0, worldZ + snap.velZ() * 5.0);
        }
    }

    private void updateWorldPos() {
        try {
            Vec3 world = com.createardunautics.core.SableSpace.toWorld(level, Vec3.atCenterOf(worldPosition));
            worldX = world.x;
            worldY = world.y;
            worldZ = world.z;
            worldPosValid = true;
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            if (!worldPosValid) {
                worldX = worldPosition.getX() + 0.5;
                worldY = worldPosition.getY() + 0.5;
                worldZ = worldPosition.getZ() + 0.5;
            }
        }
    }

    // leaves the strike target out so its buildings do not raise the floor
    private void sampleTerrain(FlightSnapshot snap) {
        try {
            if (groundClearance < 0.5) {                   // clearance 0 turns terrain avoidance off
                terrainFloorY = Double.NaN;
                return;
            }
            double vx = snap.velX();
            double vz = snap.velZ();
            double speed = Math.sqrt(vx * vx + vz * vz);
            double strikeX = Double.NaN;
            double strikeZ = Double.NaN;
            double strikeExcl = 0;
            if (oneWay && !routePoints.isEmpty() && liveWpIndex >= routePoints.size() - 1) {
                FlightInput.Waypoint target = routePoints.get(routePoints.size() - 1);
                strikeX = target.x();
                strikeZ = target.z();
                strikeExcl = Math.max(com.createardunautics.autopilot.flight.FlightCore.STRIKE_DIVE_BASE,
                        speed * com.createardunautics.autopilot.flight.FlightCore.STRIKE_DIVE_SPEED_FACTOR);
            }
            // one source for every probe so it flies the same with or without a player near
            if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
                terrainFloorY = Double.NaN;
                return;
            }
            java.nio.file.Path regionDir = TerrainOracle.regionDir(serverLevel);
            double best = Double.NEGATIVE_INFINITY;
            int probes = 0;
            int resolved = 0;
            for (int t = 0; t <= 8; t += 2) {
                double sx = worldX + vx * t;
                double sz = worldZ + vz * t;
                if (!Double.isNaN(strikeX)) {
                    double dx = sx - strikeX;
                    double dz = sz - strikeZ;
                    if (dx * dx + dz * dz < strikeExcl * strikeExcl) {
                        continue;
                    }
                }
                probes++;
                double h = TerrainOracle.surfaceY(serverLevel, regionDir, sx, sz);
                if (!Double.isNaN(h)) {
                    best = Math.max(best, h);
                    resolved++;
                }
            }
            // warm the corridor 10 to 20 s ahead so the probes find it in memory
            for (int t = 10; t <= 20; t += 5) {
                TerrainOracle.warm(serverLevel, regionDir, worldX + vx * t, worldZ + vz * t);
            }
            if (probes == 0) {
                terrainFloorY = Double.NaN;
                floorMissTicks = 0;
            } else if (resolved == probes) {
                terrainFloorY = best + groundClearance;
                floorMissTicks = 0;
            } else if ((floorMissTicks += 10) > 200) {
                // ten seconds without a complete set means no floor rather than one from a few probes
                terrainFloorY = Double.NaN;
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            terrainFloorY = Double.NaN;
        }
    }

    private void slowStepWarning(long spentUs, long now) {
        if (now - lastSlowStepLog < 600L) {
            return;
        }
        lastSlowStepLog = now;
        CrashGuard.note("autopilot " + worldPosition.toShortString() + " flight step took "
                + spentUs + " µs (expected < 100) — report this");
    }

    private void apply(FlightOutput out, long now) {
        // NaN never reaches the kinetic network or redstone so surfaces go neutral
        outAileron = finiteOrZero(out.aileron());
        outElevator = finiteOrZero(out.elevator());
        outRudder = finiteOrZero(out.rudder());
        outThrottle = finiteOrZero(out.throttle());
        liveDropActive = out.dropActive();
        for (int index : out.outputs()) {
            ioPulses.put(index, 40);
        }
        if (Double.isNaN(out.aileron() + out.elevator() + out.rudder() + out.throttle())) {
            CrashGuard.note("autopilot " + worldPosition.toShortString()
                    + " produced non-finite surfaces (bad physics state?) — forced neutral");
        }
        lastApplyTime = now;
        livePhase = out.phase();
        liveStatus = out.status();
        liveWpIndex = out.wpIndex();
        liveSpeed = out.speed();
        liveAlt = out.altitude();
        liveDist = out.distToTarget();
        liveDistRunway = out.distToRunway();
        liveTunedRates = out.tunedRates();
        liveTunedSpeed = out.tunedSpeed();
        outGyroRoll = out.gyroRoll();
        outGyroPitch = out.gyroPitch();
        if (out.limitRollDeg() > 0.0 && out.limitPitchDeg() > 0.0 && out.limitYawDeg() > 0.0) {
            double roll = clampDeg(out.limitRollDeg());
            double pitch = clampDeg(out.limitPitchDeg());
            double yaw = clampDeg(out.limitYawDeg());
            if (Math.abs(roll - maxRollDeg) > 0.05 || Math.abs(pitch - maxPitchDeg) > 0.05
                    || Math.abs(yaw - maxYawDeg) > 0.05) {
                maxRollDeg = roll;
                maxPitchDeg = pitch;
                maxYawDeg = yaw;
                setChanged();
            }
        }
        liveNeedRetune = out.needRetune();
        liveLiftExcess = out.liftExcess();
        // a user edit not yet delivered is never overwritten by the learned tag
        if (out.gainsTag() != null && gainsDelivered) {
            gainsTag = out.gainsTag();
            setChanged();
        }
        // an automatic mode change applies only while the mode is still the one stepped
        if (out.newMode() != pendingMode) {
            if (mode == pendingMode) {
                mode = out.newMode();
                setChanged();
            }
        }
    }

    public int allocateIoIndex() {
        int idx = nextIoIndex++;
        ioConfig.putIfAbsent(idx, new int[] {0, IO_IN_ENGAGE, 0});
        setChanged();
        return idx;
    }

    // argument is a Mode input's mode or a Key output's key
    public int[] ioConf(int index) {
        return ioConfig.computeIfAbsent(index, i -> new int[] {0, IO_IN_ENGAGE, 0});
    }

    public Map<Integer, int[]> ioTable() {
        return ioConfig;
    }

    public void setIoConf(int index, boolean isOutput, int function) {
        setIoConf(index, isOutput, function, 0);
    }

    public void setIoConf(int index, boolean isOutput, int function, int argument) {
        ioConfig.put(index, new int[] {isOutput ? 1 : 0, function, argument});
        setChanged();
    }

    public void removeIoConf(int index) {
        ioConfig.remove(index);
        engageInputs.remove(index);
        modeInputLast.remove(index);
        ioSeen.remove(index);
        setChanged();
    }

    public void ioInputLevel(int index, boolean powered) {
        int[] conf = ioConf(index);
        if (conf[0] != 0) {
            return;
        }
        if (conf[1] == IO_IN_ENGAGE) {
            IoInState state = engageInputs.computeIfAbsent(index, i -> new IoInState());
            state.on = powered;
            state.time = level != null ? level.getGameTime() : 0;
        } else if (conf[1] == IO_IN_MODE) {
            Boolean prev = modeInputLast.put(index, powered);
            if (powered && Boolean.FALSE.equals(prev)) {   // on the edge so the last writer wins against the UI buttons
                setMode(ApMode.byOrdinal(conf[2]));
            }
        }
    }

    public int[] boundKeys() {
        return ioConfig.values().stream().filter(conf -> conf[0] != 0 && conf[1] == IO_OUT_KEY && conf[2] != TerminalKeys.NONE)
                .mapToInt(conf -> conf[2]).distinct().toArray();
    }

    public void pilotKeys(int[] keys) {
        pilotKeys = keys;
        pilotInputTime = level != null ? level.getGameTime() : 0L;
    }

    public boolean keyHeld(int key) {
        return pilotInputFresh() && java.util.Arrays.stream(pilotKeys).anyMatch(held -> held == key);
    }

    // edges not levels so a lever left up never re-engages by itself
    private void tickEngageInputs(long now) {
        boolean any = false;
        boolean present = false;
        for (IoInState state : engageInputs.values()) {
            if (now - state.time <= 10) {
                present = true;
                if (state.on) {
                    any = true;
                }
            }
        }
        if (!present) {
            engageLevelPrev = null;
            return;
        }
        if (engageLevelPrev == null) {
            engageLevelPrev = any;                     // adopt the level silently as on world load
            return;
        }
        if (any == engageLevelPrev) {
            return;
        }
        engageLevelPrev = any;
        setMode(any ? (routePoints.isEmpty() ? ApMode.FBWB : ApMode.AUTO) : ApMode.OFF);
    }

    public int allocateServoIndex() {
        int idx = nextServoIndex++;
        servoConfig.putIfAbsent(idx, new int[] {ControlChannel.ROLL.ordinal(), 0});
        setChanged();
        return idx;
    }

    public int[] servoConf(int index) {
        return servoConfig.computeIfAbsent(index, i -> new int[] {ControlChannel.ROLL.ordinal(), 0});
    }

    public Map<Integer, int[]> servoTable() {
        return servoConfig;
    }

    public void setServoConf(int index, int channel, boolean reversed) {
        if (channel != ControlChannel.PITCH.ordinal() && channel != ControlChannel.ROLL.ordinal()
                && channel != ControlChannel.YAW.ordinal()) {
            return;
        }
        servoConfig.put(index, new int[] {channel, reversed ? 1 : 0});
        setChanged();
    }

    public void removeServoConf(int index) {
        servoConfig.remove(index);
        servoSeen.remove(index);
        setChanged();
    }

    public void servoHeartbeat(int index) {
        servoSeen.put(index, level != null ? level.getGameTime() : 0L);
    }

    public boolean servoLive(int index) {
        Long seen = servoSeen.get(index);
        return seen != null && level != null && level.getGameTime() - seen <= 40;
    }

    public void ioHeartbeat(int index) {
        ioSeen.put(index, level != null ? level.getGameTime() : 0L);
    }

    public boolean ioLive(int index) {
        Long seen = ioSeen.get(index);
        return seen != null && level != null && level.getGameTime() - seen <= 40;
    }

    public boolean hasIoInput() {
        for (int[] conf : ioConfig.values()) {
            if (conf[0] == 0) {
                return true;
            }
        }
        return false;
    }

    public boolean isDropActive() {
        return dropHoldTicks > 0;
    }

    public boolean ioPulsing(int index) {
        return ioPulses.containsKey(index);
    }

    public void pulseIo(int index) {
        ioPulses.put(index, 40);
    }

    // held state that expires so the craft is never left in a commanded turn
    public void pilotInput(int climb, int turn, int throttle) {
        pilotClimb = Math.max(-1, Math.min(1, climb));
        pilotTurn = Math.max(-1, Math.min(1, turn));
        pilotThrottle = Math.max(-1, Math.min(1, throttle));
        pilotInputTime = level != null ? level.getGameTime() : 0L;
    }

    private boolean pilotInputFresh() {
        return level != null && level.getGameTime() - pilotInputTime <= 20;
    }

    public void forceDrop() {
        dropHoldTicks = 40;
    }

    public double channelValue(ControlChannel channel) {
        if (mode == ApMode.OFF || level == null || level.getGameTime() - lastApplyTime > 15) {
            return 0.0;
        }
        return switch (channel) {
            case PITCH -> outElevator;
            case ROLL -> outAileron;
            case YAW -> outRudder;
            case THROTTLE -> outThrottle;
        };
    }

    public boolean isEngaged() {
        return mode != ApMode.OFF && level != null && level.getGameTime() - lastApplyTime <= 15;
    }

    public double maxDeflectionDeg(ControlChannel channel) {
        return switch (channel) {
            case PITCH -> maxPitchDeg;
            case ROLL -> maxRollDeg;
            case YAW -> maxYawDeg;
            case THROTTLE -> 0.0;
        };
    }

    public ApMode getMode() {
        return mode;
    }

    public void setMode(ApMode newMode) {
        this.mode = newMode;
        setChanged();
    }

    public void flyTo(double x, double y, double z) {
        if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
            guidedTarget = new FlightInput.Waypoint(x, y, z, GUIDED_RADIUS);
            setMode(ApMode.GUIDED);
        }
    }

    public VehicleType getVehicle() {
        return vehicle;
    }

    public void chooseVehicle(VehicleType type) {
        if (vehicle == null && type != null && type.available()) {
            vehicle = type;
            setChanged();
        }
    }

    public FlightInput.Waypoint getGuidedTarget() {
        return guidedTarget;
    }

    public void requestVerifyOnly() {
        verifyOnlyRequest = true;
        setMode(ApMode.AUTOTUNE);
    }

    public List<FlightInput.Waypoint> getWaypoints() {
        return waypoints;
    }

    public List<FlightInput.Waypoint> getRoutePoints() {
        return routePoints;
    }

    private void planChanged() {
        routePoints = FlightInput.points(waypoints);
        routeRows = FlightInput.rows(waypoints);
    }

    public FlightInput.Runway getRunway() {
        return runway;
    }

    public double getCruiseSet() {
        return cruiseSet;
    }

    public void updateRoute(List<FlightInput.Waypoint> waypoints) {
        List<FlightInput.Waypoint> clean = new ArrayList<>(waypoints.size());
        for (FlightInput.Waypoint wp : waypoints) {
            if (Double.isFinite(wp.x()) && Double.isFinite(wp.y()) && Double.isFinite(wp.z())
                    && Double.isFinite(wp.radius())) {
                clean.add(wp.command() >= 0 && wp.command() <= 2 ? wp
                        : new FlightInput.Waypoint(wp.x(), wp.y(), wp.z(), wp.radius()));
            }
        }
        this.waypoints = List.copyOf(clean);
        planChanged();
        setChanged();
    }

    public void updateParams(FlightInput.Runway runway, double maxPitchDeg, double maxRollDeg,
            double maxYawDeg, double cruiseSet, double approachDist, double takeoffClimb,
            double dropRadius, boolean oneWay, double groundClearance,
            boolean allowReattack, double reattackDist, double attackSpeed, double diveAngleDeg,
            int endAction, double loiterRadius, boolean keepLoaded,
            int gyroMode, int gyroRollStatic, int gyroPitchStatic, double stabClimbFactor,
            double tuneAlt, double fbwaRollDeg, double fbwaPitchUpDeg, double fbwaPitchDownDeg,
            boolean allowGoAround) {
        this.allowGoAround = allowGoAround;
        this.fbwaRollDeg = fbwaRoll(finiteOr(fbwaRollDeg, this.fbwaRollDeg));
        this.fbwaPitchUpDeg = fbwaPitch(finiteOr(fbwaPitchUpDeg, this.fbwaPitchUpDeg));
        this.fbwaPitchDownDeg = fbwaPitch(finiteOr(fbwaPitchDownDeg, this.fbwaPitchDownDeg));
        this.gyroMode = gyroMode < 0 || gyroMode > 3 ? 0 : gyroMode;
        // 0 is the gyroscope's hardest hold and readConfig clamps the same
        this.gyroRollStatic = Math.max(0, Math.min(15, gyroRollStatic));
        this.gyroPitchStatic = Math.max(0, Math.min(15, gyroPitchStatic));
        this.stabClimbFactor = Math.max(0.2, Math.min(5.0, finiteOr(stabClimbFactor, this.stabClimbFactor)));
        this.tuneAlt = Math.max(0.0, Math.min(2000.0, finiteOr(tuneAlt, this.tuneAlt)));
        this.endAction = endAction < 0 || endAction > 2 ? FlightInput.END_CYCLE : endAction;
        this.loiterRadius = Math.max(40.0, Math.min(1000.0, finiteOr(loiterRadius, this.loiterRadius)));
        this.keepLoaded = keepLoaded;
        this.allowReattack = allowReattack;
        this.reattackDist = Math.max(10.0, Math.min(1000.0, finiteOr(reattackDist, this.reattackDist)));
        this.attackSpeed = Math.max(0.0, Math.min(200.0, finiteOr(attackSpeed, this.attackSpeed)));
        double dive = finiteOr(diveAngleDeg, this.diveAngleDeg);
        this.diveAngleDeg = dive < 5.0 ? 0.0 : Math.max(10.0, Math.min(80.0, dive));
        if (runway != null && !(Double.isFinite(runway.startX()) && Double.isFinite(runway.startZ())
                && Double.isFinite(runway.endX()) && Double.isFinite(runway.endZ())
                && Double.isFinite(runway.alt()))) {
            runway = null;
        }
        maxPitchDeg = finiteOr(maxPitchDeg, this.maxPitchDeg);
        maxRollDeg = finiteOr(maxRollDeg, this.maxRollDeg);
        maxYawDeg = finiteOr(maxYawDeg, this.maxYawDeg);
        cruiseSet = finiteOr(cruiseSet, this.cruiseSet);
        approachDist = finiteOr(approachDist, this.approachDist);
        takeoffClimb = finiteOr(takeoffClimb, this.takeoffClimb);
        dropRadius = finiteOr(dropRadius, this.dropRadius);
        groundClearance = finiteOr(groundClearance, this.groundClearance);
        this.runway = runway;
        this.maxPitchDeg = clampDeg(maxPitchDeg);
        this.maxRollDeg = clampDeg(maxRollDeg);
        this.maxYawDeg = clampDeg(maxYawDeg);
        this.cruiseSet = Math.max(0.0, Math.min(200.0, cruiseSet));
        this.approachDist = Math.max(120.0, Math.min(2000.0, approachDist));
        this.takeoffClimb = Math.max(8.0, Math.min(200.0, takeoffClimb));
        this.dropRadius = Math.max(0.0, Math.min(500.0, dropRadius));
        this.oneWay = oneWay;
        this.groundClearance = Math.max(0.0, Math.min(100.0, groundClearance));
        setChanged();
    }

    public void updateGainsFromUi(double[] values) {
        FlightGains gains = currentGains();
        if (values.length >= 19) {
            gains.rollFf = values[0]; gains.rollP = values[1]; gains.rollI = values[2]; gains.rollD = values[3];
            gains.pitchFf = values[4]; gains.pitchP = values[5]; gains.pitchI = values[6]; gains.pitchD = values[7];
            gains.yawFf = values[8]; gains.yawP = values[9]; gains.yawI = values[10]; gains.yawD = values[11];
            gains.vMin = values[12]; gains.vMax = values[13]; gains.cruise = values[14];
            gains.climbMax = values[15]; gains.sinkMax = values[16];
            gains.trimThrottle = values[17]; gains.trimPitch = values[18];
            if (values.length >= 22) {
                gains.rollSign = values[19] >= 0 ? 1.0 : -1.0;
                gains.pitchSign = values[20] >= 0 ? 1.0 : -1.0;
                gains.yawSign = values[21] >= 0 ? 1.0 : -1.0;
            }
            gains.sanitize();
        }
        CompoundTag tag = new CompoundTag();
        gains.save(tag);
        gainsTag = tag;
        gainsDelivered = false;
        setChanged();
    }

    public void resetTune() {
        // explicit defaults because FlightGains.load ignores an empty tag
        CompoundTag defaults = new CompoundTag();
        new FlightGains().save(defaults);
        gainsTag = defaults;
        gainsDelivered = false;
        setChanged();
    }

    private FlightGains currentGains() {
        FlightGains gains = new FlightGains();
        if (gainsTag != null) {
            gains.load(gainsTag);
        }
        return gains;
    }

    public double[] gainsArray() {
        FlightGains g = currentGains();
        return new double[] {
                g.rollFf, g.rollP, g.rollI, g.rollD,
                g.pitchFf, g.pitchP, g.pitchI, g.pitchD,
                g.yawFf, g.yawP, g.yawI, g.yawD,
                g.vMin, g.vMax, g.cruise, g.climbMax, g.sinkMax, g.trimThrottle, g.trimPitch,
                g.rollSign, g.pitchSign, g.yawSign,
                // read-only tail for the PLAN map and updateGainsFromUi stops at 22
                g.turnRadius, g.turnSpeed};
    }

    private static double clampDeg(double deg) {
        return Math.max(5.0, Math.min(80.0, deg));
    }

    // kept clear of the 80 degrees that set off upset recovery
    private static double fbwaRoll(double deg) {
        return Math.max(5.0, Math.min(70.0, deg));
    }

    // either way kept clear of the recovery's 65 up and 50 down
    private static double fbwaPitch(double deg) {
        return Math.max(1.0, Math.min(45.0, deg));
    }

    private static double finiteOrZero(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }

    private static double finiteOr(double value, double keep) {
        return Double.isFinite(value) ? value : keep;
    }

    public Component uiPhase() {
        return livePhase;
    }

    public Component terminalStatus() {
        return liveStatus;
    }

    public double getMaxPitchDeg() {
        return maxPitchDeg;
    }

    public double getMaxRollDeg() {
        return maxRollDeg;
    }

    public double getMaxYawDeg() {
        return maxYawDeg;
    }

    public double getApproachDist() {
        return approachDist;
    }

    public double getTakeoffClimb() {
        return takeoffClimb;
    }

    public double getDropRadius() {
        return dropRadius;
    }

    public boolean isOneWay() {
        return oneWay;
    }

    public double getGroundClearance() {
        return groundClearance;
    }

    public boolean isAllowReattack() {
        return allowReattack;
    }

    public boolean isAllowGoAround() {
        return allowGoAround;
    }

    public double getReattackDist() {
        return reattackDist;
    }

    public double getAttackSpeed() {
        return attackSpeed;
    }

    public double getDiveAngleDeg() {
        return diveAngleDeg;
    }

    public int getEndAction() {
        return endAction;
    }

    public double getLoiterRadius() {
        return loiterRadius;
    }

    public int getGyroMode() {
        return gyroMode;
    }

    public int getGyroRollStatic() {
        return gyroRollStatic;
    }

    public int getGyroPitchStatic() {
        return gyroPitchStatic;
    }

    public double getStabClimbFactor() {
        return stabClimbFactor;
    }

    public double getTuneAlt() {
        return tuneAlt;
    }

    public double getFbwaRollDeg() {
        return fbwaRollDeg;
    }

    public double getFbwaPitchUpDeg() {
        return fbwaPitchUpDeg;
    }

    public double getFbwaPitchDownDeg() {
        return fbwaPitchDownDeg;
    }

    // 15 is the weakest hold so mode none grips nothing
    public int gyroSignal(boolean pitchAxis) {
        if (level != null) {
            // a read means an emitter exists which gyroCommandable() looks for
            gyroPolled = level.getGameTime();
        }
        if (gyroMode == 0) {
            return 15;
        }
        if (isEngaged() && liveHasShip) {
            return pitchAxis ? outGyroPitch : outGyroRoll;
        }
        return pitchAxis ? gyroPitchStatic : gyroRollStatic;
    }

    public boolean isKeepLoaded() {
        return keepLoaded;
    }

    public double[] uiStatus() {
        return new double[] {liveSpeed, liveAlt, liveDist, liveWpIndex,
                liveHasShip ? 1 : 0, liveTunedRates ? 1 : 0, liveTunedSpeed ? 1 : 0,
                liveDistRunway, liveNeedRetune ? 1 : 0, liveLiftExcess ? 1 : 0,
                // the latch not the flag because a terminal drop only sets the latch
                isDropActive() ? 1 : 0};
    }

    // rad with FlightState's signs and null without fresh physics
    public double[] attitude() {
        FlightSnapshot snap = physSnapshot;
        if (snap == null || level == null || level.getGameTime() - snap.gameTime() > 3) {
            return null;
        }
        double[] f = snap.rotate(snap.noseX(), snap.noseY(), snap.noseZ());
        double[] u = snap.rotate(0.0, 1.0, 0.0);
        double rightY = f[2] * u[0] - f[0] * u[2];
        double pitch = Math.asin(Math.max(-1.0, Math.min(1.0, f[1])));
        double roll = Math.atan2(-rightY, u[1]);
        return new double[] {roll, pitch};
    }

    public net.minecraft.core.Direction nose() {
        return getBlockState().getValue(Autopilot2Block.FACING);
    }

    public double[] predictedPath() {
        return mode != ApMode.OFF && liveHasShip ? core.predictPath() : new double[0];
    }

    // world x z and yaw in rad clockwise from north
    public double[] planePose() {
        FlightSnapshot snap = physSnapshot;
        double yaw = Double.NaN;
        if (snap != null) {
            double[] fwd = snap.rotate(snap.noseX(), snap.noseY(), snap.noseZ());
            yaw = Math.atan2(fwd[0], -fwd[2]);
        }
        return new double[] {worldX, worldZ, yaw};
    }

    public CompoundTag writeConfig(CompoundTag tag) {
        ListTag wps = new ListTag();
        for (FlightInput.Waypoint wp : waypoints) {
            CompoundTag w = new CompoundTag();
            w.putDouble("x", wp.x());
            w.putDouble("y", wp.y());
            w.putDouble("z", wp.z());
            w.putDouble("r", wp.radius());
            w.putInt("c", wp.command());
            wps.add(w);
        }
        tag.put("Waypoints", wps);
        if (runway != null) {
            CompoundTag r = new CompoundTag();
            r.putDouble("sx", runway.startX());
            r.putDouble("sz", runway.startZ());
            r.putDouble("ex", runway.endX());
            r.putDouble("ez", runway.endZ());
            r.putDouble("alt", runway.alt());
            tag.put("Runway", r);
        }
        tag.putDouble("MaxPitch", maxPitchDeg);
        tag.putDouble("MaxRoll", maxRollDeg);
        tag.putDouble("MaxYaw", maxYawDeg);
        tag.putDouble("CruiseSet", cruiseSet);
        tag.putDouble("ApproachDist", approachDist);
        tag.putDouble("TakeoffClimb", takeoffClimb);
        tag.putDouble("DropRadius", dropRadius);
        tag.putBoolean("OneWay", oneWay);
        tag.putDouble("GroundClearance", groundClearance);
        tag.putBoolean("AllowReattack", allowReattack);
        tag.putBoolean("AllowGoAround", allowGoAround);
        tag.putDouble("ReattackDist", reattackDist);
        tag.putDouble("AttackSpeed", attackSpeed);
        tag.putDouble("DiveAngle", diveAngleDeg);
        tag.putInt("EndAction", endAction);
        tag.putDouble("LoiterRadius", loiterRadius);
        tag.putBoolean("KeepLoaded", keepLoaded);
        tag.putInt("GyroMode", gyroMode);
        tag.putInt("GyroRollSig", gyroRollStatic);
        tag.putInt("GyroPitchSig", gyroPitchStatic);
        tag.putDouble("StabClimb", stabClimbFactor);
        tag.putDouble("TuneAlt", tuneAlt);
        tag.putDouble("FbwaRoll", fbwaRollDeg);
        tag.putDouble("FbwaPitchUp", fbwaPitchUpDeg);
        tag.putDouble("FbwaPitchDown", fbwaPitchDownDeg);
        if (gainsTag != null) {
            tag.put("Gains", gainsTag.copy());
        }
        ListTag ios = new ListTag();
        for (Map.Entry<Integer, int[]> entry : ioConfig.entrySet()) {
            CompoundTag io = new CompoundTag();
            io.putInt("idx", entry.getKey());
            io.putInt("out", entry.getValue()[0]);
            io.putInt("fn", entry.getValue()[1]);
            io.putInt("arg", entry.getValue()[2]);
            ios.add(io);
        }
        tag.put("IoTable", ios);
        tag.putInt("NextIo", nextIoIndex);
        ListTag servos = new ListTag();
        for (Map.Entry<Integer, int[]> entry : servoConfig.entrySet()) {
            CompoundTag servo = new CompoundTag();
            servo.putInt("idx", entry.getKey());
            servo.putInt("ch", entry.getValue()[0]);
            servo.putInt("rev", entry.getValue()[1]);
            servos.add(servo);
        }
        tag.put("ServoTable", servos);
        tag.putInt("NextServo", nextServoIndex);
        return tag;
    }

    public void readConfig(CompoundTag tag) {
        List<FlightInput.Waypoint> wps = new ArrayList<>();
        for (Tag t : tag.getList("Waypoints", Tag.TAG_COMPOUND)) {
            CompoundTag w = (CompoundTag) t;
            int command = w.getInt("c");
            wps.add(new FlightInput.Waypoint(w.getDouble("x"), w.getDouble("y"), w.getDouble("z"),
                    Math.max(3.0, w.getDouble("r")), command >= 0 && command <= 2 ? command : 0));
            if (wps.size() >= 64) {
                break;
            }
        }
        waypoints = List.copyOf(wps);
        planChanged();
        if (tag.contains("Runway")) {
            CompoundTag r = tag.getCompound("Runway");
            runway = new FlightInput.Runway(r.getDouble("sx"), r.getDouble("sz"),
                    r.getDouble("ex"), r.getDouble("ez"), r.getDouble("alt"));
        } else {
            runway = null;
        }
        maxPitchDeg = tag.contains("MaxPitch") ? clampDeg(tag.getDouble("MaxPitch")) : 25.0;
        maxRollDeg = tag.contains("MaxRoll") ? clampDeg(tag.getDouble("MaxRoll")) : 30.0;
        maxYawDeg = tag.contains("MaxYaw") ? clampDeg(tag.getDouble("MaxYaw")) : 20.0;
        cruiseSet = tag.getDouble("CruiseSet");
        approachDist = tag.contains("ApproachDist") ? Math.max(120.0, tag.getDouble("ApproachDist")) : 400.0;
        takeoffClimb = tag.contains("TakeoffClimb") ? Math.max(8.0, tag.getDouble("TakeoffClimb")) : 30.0;
        dropRadius = tag.contains("DropRadius") ? tag.getDouble("DropRadius") : 30.0;
        oneWay = tag.getBoolean("OneWay");
        groundClearance = tag.contains("GroundClearance")
                ? Math.max(0.0, Math.min(100.0, finiteOr(tag.getDouble("GroundClearance"), 20.0))) : 20.0;
        allowReattack = !tag.contains("AllowReattack") || tag.getBoolean("AllowReattack");
        allowGoAround = !tag.contains("AllowGoAround") || tag.getBoolean("AllowGoAround");
        reattackDist = tag.contains("ReattackDist")
                ? Math.max(10.0, Math.min(1000.0, finiteOr(tag.getDouble("ReattackDist"), 60.0))) : 60.0;
        attackSpeed = tag.contains("AttackSpeed")
                ? Math.max(0.0, Math.min(200.0, finiteOr(tag.getDouble("AttackSpeed"), 0.0))) : 0.0;
        double diveTag = tag.contains("DiveAngle") ? finiteOr(tag.getDouble("DiveAngle"), 0.0) : 0.0;
        diveAngleDeg = diveTag < 5.0 ? 0.0 : Math.max(10.0, Math.min(80.0, diveTag));
        int endTag = tag.contains("EndAction") ? tag.getInt("EndAction") : FlightInput.END_CYCLE;
        endAction = endTag < 0 || endTag > 2 ? FlightInput.END_CYCLE : endTag;
        loiterRadius = tag.contains("LoiterRadius")
                ? Math.max(40.0, Math.min(1000.0, finiteOr(tag.getDouble("LoiterRadius"), 120.0))) : 120.0;
        keepLoaded = tag.getBoolean("KeepLoaded");
        int gm = tag.contains("GyroMode") ? tag.getInt("GyroMode") : 0;
        gyroMode = gm < 0 || gm > 3 ? 0 : gm;
        // from 0 because 0 is the gyroscope's hardest hold
        gyroRollStatic = tag.contains("GyroRollSig")
                ? Math.max(0, Math.min(15, tag.getInt("GyroRollSig"))) : 15;
        gyroPitchStatic = tag.contains("GyroPitchSig")
                ? Math.max(0, Math.min(15, tag.getInt("GyroPitchSig"))) : 15;
        tuneAlt = tag.contains("TuneAlt") ? tag.getDouble("TuneAlt") : 0.0;
        stabClimbFactor = tag.contains("StabClimb")
                ? Math.max(0.2, Math.min(5.0, finiteOr(tag.getDouble("StabClimb"), 1.0))) : 1.0;
        fbwaRollDeg = tag.contains("FbwaRoll")
                ? fbwaRoll(finiteOr(tag.getDouble("FbwaRoll"), FBWA_ROLL_DEFAULT)) : FBWA_ROLL_DEFAULT;
        fbwaPitchUpDeg = tag.contains("FbwaPitchUp")
                ? fbwaPitch(finiteOr(tag.getDouble("FbwaPitchUp"), FBWA_UP_DEFAULT)) : FBWA_UP_DEFAULT;
        fbwaPitchDownDeg = tag.contains("FbwaPitchDown")
                ? fbwaPitch(finiteOr(tag.getDouble("FbwaPitchDown"), FBWA_DOWN_DEFAULT)) : FBWA_DOWN_DEFAULT;
        gainsTag =tag.contains("Gains") ? tag.getCompound("Gains").copy() : null;
        gainsDelivered = false;
        ioConfig.clear();
        for (Tag t : tag.getList("IoTable", Tag.TAG_COMPOUND)) {
            CompoundTag io = (CompoundTag) t;
            int fn = io.getInt("fn");
            // a Mode input saved before it had an argument means AUTO
            int fallback = io.getInt("out") == 0 && fn == IO_IN_MODE ? ApMode.AUTO.ordinal() : 0;
            ioConfig.put(io.getInt("idx"), new int[] {io.getInt("out"), fn,
                    io.contains("arg") ? io.getInt("arg") : fallback});
        }
        nextIoIndex = Math.max(1, tag.getInt("NextIo"));
        servoConfig.clear();
        for (Tag t : tag.getList("ServoTable", Tag.TAG_COMPOUND)) {
            CompoundTag servo = (CompoundTag) t;
            int channel = servo.getInt("ch");      // this can come from a hand-edited config file
            servoConfig.put(servo.getInt("idx"), new int[] {channel >= 0 && channel <= 2
                    ? channel : ControlChannel.ROLL.ordinal(), servo.getInt("rev")});
        }
        nextServoIndex = Math.max(1, tag.getInt("NextServo"));
    }

    public void importConfig(CompoundTag tag) {
        readConfig(tag);
        setChanged();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putUUID("ApId", apId);
        tag.putInt("Vehicle", vehicle != null ? vehicle.ordinal() : -1);
        tag.putInt("Mode", mode.ordinal());
        if (guidedTarget != null) {
            tag.putDouble("GuidedX", guidedTarget.x());
            tag.putDouble("GuidedY", guidedTarget.y());
            tag.putDouble("GuidedZ", guidedTarget.z());
        }
        writeConfig(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.hasUUID("ApId")) {
            apId = tag.getUUID("ApId");
        }
        // no tag means saved before there were types so a plane
        vehicle = tag.contains("Vehicle") ? VehicleType.byOrdinal(tag.getInt("Vehicle")) : VehicleType.PLANE;
        mode = ApMode.byOrdinal(tag.getInt("Mode"));
        guidedTarget = tag.contains("GuidedX") ? new FlightInput.Waypoint(tag.getDouble("GuidedX"),
                tag.getDouble("GuidedY"), tag.getDouble("GuidedZ"), GUIDED_RADIUS) : null;
        readConfig(tag);
    }

    private final java.util.ArrayList<Component> tuneLog = new java.util.ArrayList<>();

    public java.util.List<Component> tuneLog() {
        return tuneLog;
    }

    private void drainTuneNotes() {
        Component line;
        while ((line = core.pollTuneNote()) != null) {
            tuneLog.add(line);
            while (tuneLog.size() > 12) {
                tuneLog.remove(0);
            }
            if (level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                // the file is always English and the screen keeps the player's language
                FlightTelemetry.tuneLine(serverLevel.getServer(), shortId(apId), Lang.forLog(line));
            }
            setChanged();
        }
    }

    private void recordTelemetry(FlightOutput result, long now) {
        if (!FlightTelemetry.shouldSample(now) || !(level instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
            return;
        }
        try {
            FlightTelemetry.Row row = new FlightTelemetry.Row();
            row.tick = now;
            row.apId = shortId(apId);
            ServerSubLevel ship = shipRef;
            row.shipId = ship == null ? "" : shortId(ship.getUniqueId());
            row.mode = mode.name();
            row.phase = Lang.english(result.phase());

            core.writeTelemetry(row);

            row.aileron = result.aileron();
            row.elevator = result.elevator();
            row.rudder = result.rudder();
            row.throttle = result.throttle();
            row.aileronDeg = result.aileron() * maxRollDeg;
            row.elevatorDeg = result.elevator() * maxPitchDeg;
            row.rudderDeg = result.rudder() * maxYawDeg;
            row.maxRollDeg = maxRollDeg;
            row.maxPitchDeg = maxPitchDeg;
            row.maxYawDeg = maxYawDeg;
            row.aileronPhys = surfacePhysFresh(0, now);
            row.elevatorPhys = surfacePhysFresh(1, now);
            row.rudderPhys = surfacePhysFresh(2, now);

            row.distToTarget = result.distToTarget();
            row.distToRunway = result.distToRunway();
            row.dropActive = result.dropActive() ? 1.0 : 0.0;
            row.tunedRates = result.tunedRates() ? 1.0 : 0.0;
            row.tunedSpeed = result.tunedSpeed() ? 1.0 : 0.0;

            FlightTelemetry.submit(serverLevel.getServer(), row);
        } catch (Throwable throwable) {
            com.createardunautics.core.CrashGuard.rethrowIfFatal(throwable);
            FlightTelemetry.setEnabled(false);
        }
    }

    private static String shortId(java.util.UUID id) {
        return id == null ? "" : id.toString().substring(0, 8);
    }
}
