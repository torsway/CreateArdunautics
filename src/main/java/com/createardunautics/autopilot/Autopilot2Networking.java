package com.createardunautics.autopilot;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.autopilot.flight.ApMode;
import com.createardunautics.autopilot.flight.FlightInput;
import com.createardunautics.core.Lang;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Networking for the autopilot window and terminal and the map tiles
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID)
public class Autopilot2Networking {

    // 12 PID 7 speeds and trims 3 axis signs and the read-only turn radius and turn speed
    public static final int GAINS_LEN = 24;

    private static final Map<java.util.UUID, long[]> MAP_BUDGET = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<java.util.UUID, BlockPos> TERMINAL_WINDOW = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_KEYS = 64;
    private static final byte[] TILE_UNCHANGED = new byte[0];

    /**
     * One IO table row with live when its block reported in the last two seconds
     */
    public record IoRow(int index, boolean isOutput, int function, int argument, boolean live) {}

    /** One servo table row with channel a ControlChannel ordinal and live as in IoRow */
    public record ServoRow(int index, int channel, boolean reversed, boolean live) {}

    private static void writeWaypoints(FriendlyByteBuf buf, List<FlightInput.Waypoint> wps) {
        buf.writeVarInt(wps.size());
        for (FlightInput.Waypoint wp : wps) {
            buf.writeDouble(wp.x());
            buf.writeDouble(wp.y());
            buf.writeDouble(wp.z());
            buf.writeDouble(wp.radius());
            buf.writeVarInt(wp.command());
        }
    }

    // components not strings so every client renders the text in its own language
    private static void writeText(FriendlyByteBuf buf, Component text) {
        ComponentSerialization.TRUSTED_CONTEXT_FREE_STREAM_CODEC.encode(buf, text);
    }

    private static Component readText(FriendlyByteBuf buf) {
        return ComponentSerialization.TRUSTED_CONTEXT_FREE_STREAM_CODEC.decode(buf);
    }

    private static List<FlightInput.Waypoint> readWaypoints(FriendlyByteBuf buf) {
        int count = Math.min(buf.readVarInt(), 64);
        List<FlightInput.Waypoint> wps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            wps.add(new FlightInput.Waypoint(buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    Math.max(3.0, buf.readDouble()), buf.readVarInt()));
        }
        return wps;
    }

    private static void writeRunway(FriendlyByteBuf buf, FlightInput.Runway runway) {
        buf.writeBoolean(runway != null);
        if (runway != null) {
            buf.writeDouble(runway.startX());
            buf.writeDouble(runway.startZ());
            buf.writeDouble(runway.endX());
            buf.writeDouble(runway.endZ());
            buf.writeDouble(runway.alt());
        }
    }

    private static FlightInput.Runway readRunway(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) {
            return null;
        }
        return new FlightInput.Runway(buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readDouble(), buf.readDouble());
    }

    private static void writeGuided(FriendlyByteBuf buf, FlightInput.Waypoint target) {
        buf.writeBoolean(target != null);
        if (target != null) {
            buf.writeDouble(target.x());
            buf.writeDouble(target.y());
            buf.writeDouble(target.z());
        }
    }

    private static FlightInput.Waypoint readGuided(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) {
            return null;
        }
        return new FlightInput.Waypoint(buf.readDouble(), buf.readDouble(), buf.readDouble(), 0.0);
    }

    private static void writeGains(FriendlyByteBuf buf, double[] gains) {
        for (int i = 0; i < GAINS_LEN; i++) {
            buf.writeDouble(i < gains.length ? gains[i] : 0.0);
        }
    }

    private static double[] readGains(FriendlyByteBuf buf) {
        double[] gains = new double[GAINS_LEN];
        for (int i = 0; i < GAINS_LEN; i++) {
            gains[i] = buf.readDouble();
        }
        return gains;
    }

    private static void writeIoRows(FriendlyByteBuf buf, List<IoRow> rows) {
        buf.writeVarInt(rows.size());
        for (IoRow row : rows) {
            buf.writeVarInt(row.index());
            buf.writeBoolean(row.isOutput());
            buf.writeVarInt(row.function());
            buf.writeVarInt(row.argument());
            buf.writeBoolean(row.live());
        }
    }

    private static List<IoRow> readIoRows(FriendlyByteBuf buf) {
        int count = Math.min(buf.readVarInt(), 128);
        List<IoRow> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(new IoRow(buf.readVarInt(), buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean()));
        }
        return rows;
    }

    private static void writePath(FriendlyByteBuf buf, double[] path) {
        buf.writeVarInt(path.length);
        for (double value : path) {
            buf.writeDouble(value);
        }
    }

    private static double[] readPath(FriendlyByteBuf buf) {
        double[] path = new double[Math.min(buf.readVarInt(), 512)];
        for (int i = 0; i < path.length; i++) {
            path[i] = buf.readDouble();
        }
        return path;
    }

    private static void writeServoRows(FriendlyByteBuf buf, List<ServoRow> rows) {
        buf.writeVarInt(rows.size());
        for (ServoRow row : rows) {
            buf.writeVarInt(row.index());
            buf.writeVarInt(row.channel());
            buf.writeBoolean(row.reversed());
            buf.writeBoolean(row.live());
        }
    }

    private static List<ServoRow> readServoRows(FriendlyByteBuf buf) {
        int count = Math.min(buf.readVarInt(), 128);
        List<ServoRow> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(new ServoRow(buf.readVarInt(), buf.readVarInt(), buf.readBoolean(), buf.readBoolean()));
        }
        return rows;
    }

    /** Server to client full UI state that opens the screen or refreshes an open one */
    public record UiPayload(BlockPos pos, int mode, List<FlightInput.Waypoint> waypoints,
                            FlightInput.Runway runway, double maxPitch, double maxRoll, double maxYaw,
                            double cruiseSet, double approachDist, double takeoffClimb,
                            double dropRadius, boolean oneWay, double groundClearance,
                            boolean allowReattack, double reattackDist,
                            double attackSpeed, double diveAngleDeg,
                            int endAction, double loiterRadius, boolean keepLoaded,
                            int gyroMode, int gyroRollStatic, int gyroPitchStatic,
                            double stabClimbFactor, double tuneAlt, double[] fbwa,
                            double[] gains, List<IoRow> ioRows,
                            Component phase, double speed, double alt, double dist, double distRunway,
                            int wpIndex, boolean hasShip, boolean tunedRates, boolean tunedSpeed,
                            boolean needRetune, boolean liftExcess, boolean dropActive,
                            double planeX, double planeZ, double planeYaw,
                            List<Component> tuneLog, boolean allowGoAround, double roll, double pitch,
                            FlightInput.Waypoint guided, double[] path, List<ServoRow> servoRows,
                            java.util.UUID mapWorld, boolean open)
            implements CustomPacketPayload {
        public static final Type<UiPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_ui"));
        public static final StreamCodec<FriendlyByteBuf, UiPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.mode());
                    writeWaypoints(buf, p.waypoints());
                    writeRunway(buf, p.runway());
                    buf.writeDouble(p.maxPitch());
                    buf.writeDouble(p.maxRoll());
                    buf.writeDouble(p.maxYaw());
                    buf.writeDouble(p.cruiseSet());
                    buf.writeDouble(p.approachDist());
                    buf.writeDouble(p.takeoffClimb());
                    buf.writeDouble(p.dropRadius());
                    buf.writeBoolean(p.oneWay());
                    buf.writeDouble(p.groundClearance());
                    buf.writeBoolean(p.allowReattack());
                    buf.writeDouble(p.reattackDist());
                    buf.writeDouble(p.attackSpeed());
                    buf.writeDouble(p.diveAngleDeg());
                    buf.writeVarInt(p.endAction());
                    buf.writeDouble(p.loiterRadius());
                    buf.writeBoolean(p.keepLoaded());
                    buf.writeVarInt(p.gyroMode());
                    buf.writeVarInt(p.gyroRollStatic());
                    buf.writeVarInt(p.gyroPitchStatic());
                    buf.writeDouble(p.stabClimbFactor());
                    buf.writeDouble(p.tuneAlt());
                    writeFbwa(buf, p.fbwa());
                    writeGains(buf, p.gains());
                    writeIoRows(buf, p.ioRows());
                    writeText(buf, p.phase());
                    buf.writeDouble(p.speed());
                    buf.writeDouble(p.alt());
                    buf.writeDouble(p.dist());
                    buf.writeDouble(p.distRunway());
                    buf.writeVarInt(p.wpIndex());
                    buf.writeBoolean(p.hasShip());
                    buf.writeBoolean(p.tunedRates());
                    buf.writeBoolean(p.tunedSpeed());
                    buf.writeBoolean(p.needRetune());
                    buf.writeBoolean(p.liftExcess());
                    buf.writeBoolean(p.dropActive());
                    buf.writeDouble(p.planeX());
                    buf.writeDouble(p.planeZ());
                    buf.writeDouble(p.planeYaw());
                    buf.writeVarInt(p.tuneLog().size());
                    for (Component line : p.tuneLog()) {
                        writeText(buf, line);
                    }
                    buf.writeBoolean(p.allowGoAround());
                    buf.writeDouble(p.roll());
                    buf.writeDouble(p.pitch());
                    writeGuided(buf, p.guided());
                    writePath(buf, p.path());
                    writeServoRows(buf, p.servoRows());
                    buf.writeUUID(p.mapWorld());
                    buf.writeBoolean(p.open());
                },
                buf -> new UiPayload(buf.readBlockPos(), buf.readVarInt(), readWaypoints(buf),
                        readRunway(buf), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readBoolean(), buf.readDouble(), buf.readBoolean(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(),
                        buf.readVarInt(), buf.readDouble(), buf.readBoolean(),
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readDouble(),
                        buf.readDouble(), readFbwa(buf), readGains(buf), readIoRows(buf),
                        readText(buf), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(),
                        buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), readTuneLog(buf), buf.readBoolean(),
                        buf.readDouble(), buf.readDouble(), readGuided(buf), readPath(buf), readServoRows(buf),
                        buf.readUUID(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static void writeFbwa(FriendlyByteBuf buf, double[] fbwa) {
        for (int i = 0; i < 3; i++) {
            buf.writeDouble(fbwa != null && i < fbwa.length ? fbwa[i] : Double.NaN);
        }
    }

    private static double[] readFbwa(FriendlyByteBuf buf) {
        return new double[] {buf.readDouble(), buf.readDouble(), buf.readDouble()};
    }

    private static List<Component> readTuneLog(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<Component> lines = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            lines.add(readText(buf));
        }
        return lines;
    }

    public record PickVehiclePayload(BlockPos pos, boolean openUi) implements CustomPacketPayload {
        public static final Type<PickVehiclePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_pick_vehicle"));
        public static final StreamCodec<FriendlyByteBuf, PickVehiclePayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeBoolean(p.openUi());
                },
                buf -> new PickVehiclePayload(buf.readBlockPos(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SetVehiclePayload(BlockPos pos, int vehicle, boolean openUi) implements CustomPacketPayload {
        public static final Type<SetVehiclePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_set_vehicle"));
        public static final StreamCodec<FriendlyByteBuf, SetVehiclePayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.vehicle());
                    buf.writeBoolean(p.openUi());
                },
                buf -> new SetVehiclePayload(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server switch mode where the RTL button sends LAND */
    public record SetModePayload(BlockPos pos, int mode) implements CustomPacketPayload {
        public static final Type<SetModePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_set_mode"));
        public static final StreamCodec<FriendlyByteBuf, SetModePayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.mode());
                },
                buf -> new SetModePayload(buf.readBlockPos(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record FlyToPayload(BlockPos pos, double x, double y, double z) implements CustomPacketPayload {
        public static final Type<FlyToPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_fly_to"));
        public static final StreamCodec<FriendlyByteBuf, FlyToPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeDouble(p.x());
                    buf.writeDouble(p.y());
                    buf.writeDouble(p.z());
                },
                buf -> new FlyToPayload(buf.readBlockPos(), buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server fly the check route changing nothing from a right click on Autotune */
    public record VerifyOnlyPayload(BlockPos pos) implements CustomPacketPayload {
        public static final Type<VerifyOnlyPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_verify_only"));
        public static final StreamCodec<FriendlyByteBuf, VerifyOnlyPayload> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeBlockPos(p.pos()),
                buf -> new VerifyOnlyPayload(buf.readBlockPos()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SaveRoutePayload(BlockPos pos, List<FlightInput.Waypoint> waypoints)
            implements CustomPacketPayload {
        public static final Type<SaveRoutePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_save_route"));
        public static final StreamCodec<FriendlyByteBuf, SaveRoutePayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    writeWaypoints(buf, p.waypoints());
                },
                buf -> new SaveRoutePayload(buf.readBlockPos(), readWaypoints(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SaveParamsPayload(BlockPos pos, FlightInput.Runway runway, double maxPitch,
                                    double maxRoll, double maxYaw, double cruiseSet,
                                    double approachDist, double takeoffClimb, double dropRadius,
                                    boolean oneWay, double groundClearance,
                                    boolean allowReattack, double reattackDist,
                                    double attackSpeed, double diveAngleDeg,
                                    int endAction, double loiterRadius, boolean keepLoaded,
                                    int gyroMode, int gyroRollStatic, int gyroPitchStatic,
                                    double stabClimbFactor, double tuneAlt, double[] fbwa,
                                    double[] gains, boolean allowGoAround)
            implements CustomPacketPayload {
        public static final Type<SaveParamsPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_save_params"));
        public static final StreamCodec<FriendlyByteBuf, SaveParamsPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    writeRunway(buf, p.runway());
                    buf.writeDouble(p.maxPitch());
                    buf.writeDouble(p.maxRoll());
                    buf.writeDouble(p.maxYaw());
                    buf.writeDouble(p.cruiseSet());
                    buf.writeDouble(p.approachDist());
                    buf.writeDouble(p.takeoffClimb());
                    buf.writeDouble(p.dropRadius());
                    buf.writeBoolean(p.oneWay());
                    buf.writeDouble(p.groundClearance());
                    buf.writeBoolean(p.allowReattack());
                    buf.writeDouble(p.reattackDist());
                    buf.writeDouble(p.attackSpeed());
                    buf.writeDouble(p.diveAngleDeg());
                    buf.writeVarInt(p.endAction());
                    buf.writeDouble(p.loiterRadius());
                    buf.writeBoolean(p.keepLoaded());
                    buf.writeVarInt(p.gyroMode());
                    buf.writeVarInt(p.gyroRollStatic());
                    buf.writeVarInt(p.gyroPitchStatic());
                    buf.writeDouble(p.stabClimbFactor());
                    buf.writeDouble(p.tuneAlt());
                    writeFbwa(buf, p.fbwa());
                    writeGains(buf, p.gains());
                    buf.writeBoolean(p.allowGoAround());
                },
                buf -> new SaveParamsPayload(buf.readBlockPos(), readRunway(buf), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readBoolean(), buf.readDouble(),
                        buf.readBoolean(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readVarInt(), buf.readDouble(), buf.readBoolean(),
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readDouble(),
                        buf.readDouble(), readFbwa(buf), readGains(buf), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SetIoPayload(BlockPos pos, int index, boolean isOutput, int function, int argument, boolean remove)
            implements CustomPacketPayload {
        public static final Type<SetIoPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_set_io"));
        public static final StreamCodec<FriendlyByteBuf, SetIoPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.index());
                    buf.writeBoolean(p.isOutput());
                    buf.writeVarInt(p.function());
                    buf.writeVarInt(p.argument());
                    buf.writeBoolean(p.remove());
                },
                buf -> new SetIoPayload(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean(),
                        buf.readVarInt(), buf.readVarInt(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SetServoPayload(BlockPos pos, int index, int channel, boolean reversed, boolean remove)
            implements CustomPacketPayload {
        public static final Type<SetServoPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_set_servo"));
        public static final StreamCodec<FriendlyByteBuf, SetServoPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.index());
                    buf.writeVarInt(p.channel());
                    buf.writeBoolean(p.reversed());
                    buf.writeBoolean(p.remove());
                },
                buf -> new SetServoPayload(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(),
                        buf.readBoolean(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionPayload(BlockPos pos, int action, String data) implements CustomPacketPayload {
        public static final int REFRESH = 0;
        public static final int EXPORT = 1;
        public static final int RESET_TUNE = 2;
        public static final int IMPORT = 3;
        public static final Type<ActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_action"));
        public static final StreamCodec<FriendlyByteBuf, ActionPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.action());
                    buf.writeUtf(p.data(), 262144);
                },
                buf -> new ActionPayload(buf.readBlockPos(), buf.readVarInt(), buf.readUtf(262144)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Client to server one map tile with the stamp of the client's copy or negative with none
     */
    public record MapTileRequestPayload(int x0, int z0, int step, int stamp) implements CustomPacketPayload {
        public static final Type<MapTileRequestPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_map_req"));
        public static final StreamCodec<FriendlyByteBuf, MapTileRequestPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeInt(p.x0());
                    buf.writeInt(p.z0());
                    buf.writeVarInt(p.step());
                    buf.writeInt(p.stamp());
                },
                buf -> new MapTileRequestPayload(buf.readInt(), buf.readInt(), buf.readVarInt(), buf.readInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client 128x128 map colors of one tile or none when unchanged or refused */
    public record MapTileDataPayload(int x0, int z0, int step, int stamp, byte[] colors)
            implements CustomPacketPayload {
        public static final Type<MapTileDataPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_map_data"));
        public static final StreamCodec<FriendlyByteBuf, MapTileDataPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeInt(p.x0());
                    buf.writeInt(p.z0());
                    buf.writeVarInt(p.step());
                    buf.writeInt(p.stamp());
                    buf.writeByteArray(p.colors());
                },
                buf -> new MapTileDataPayload(buf.readInt(), buf.readInt(), buf.readVarInt(), buf.readInt(),
                        buf.readByteArray(MapTileBuilder.TILE_SIZE * MapTileBuilder.TILE_SIZE)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Client to server one terminal frame sent every tick so held input expires on its own
     */
    public record TerminalInputPayload(BlockPos pos, int climb, int turn, int throttle, int action, int[] keys)
            implements CustomPacketPayload {
        public static final int ACTION_NONE = 0;
        public static final int ACTION_DROP = 1;
        public static final int ACTION_WINDOW = 2;
        // plus the ordinal of the mode asked for
        public static final int ACTION_MODE = 16;
        public static final java.util.Set<ApMode> TERMINAL_MODES = java.util.EnumSet.of(ApMode.OFF, ApMode.FBWA,
                ApMode.FBWB, ApMode.AUTO, ApMode.LAND, ApMode.LOITER, ApMode.TAKEOFF);
        public static final Type<TerminalInputPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_term_in"));
        public static final StreamCodec<FriendlyByteBuf, TerminalInputPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.climb() + 1);
                    buf.writeVarInt(p.turn() + 1);
                    buf.writeVarInt(p.throttle() + 1);
                    buf.writeVarInt(p.action());
                    buf.writeVarIntArray(p.keys());
                },
                buf -> new TerminalInputPayload(buf.readBlockPos(), buf.readVarInt() - 1,
                        buf.readVarInt() - 1, buf.readVarInt() - 1, buf.readVarInt(), buf.readVarIntArray(MAX_KEYS)));

        public static int modeAction(ApMode mode) {
            return ACTION_MODE + mode.ordinal();
        }

        public static ApMode modeOf(int action) {
            int ordinal = action - ACTION_MODE;
            if (ordinal < 0 || ordinal >= ApMode.values().length) {
                return null;
            }
            ApMode mode = ApMode.values()[ordinal];
            return TERMINAL_MODES.contains(mode) ? mode : null;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record TerminalUiPayload(BlockPos pos, int openKind, boolean linked, int mode, Component status,
                                    double speed, double alt, double heading, boolean hasShip, int[] keys)
            implements CustomPacketPayload {
        // never opens anything or closing the screen reopens it when the last packet is answered
        public static final int OPEN_NONE = 0;
        public static final int OPEN_MENU = 1;
        public static final int OPEN_CONTROL = 2;
        public static final Type<TerminalUiPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_term_ui"));
        public static final StreamCodec<FriendlyByteBuf, TerminalUiPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeVarInt(p.openKind());
                    buf.writeBoolean(p.linked());
                    buf.writeVarInt(p.mode());
                    writeText(buf, p.status());
                    buf.writeDouble(p.speed());
                    buf.writeDouble(p.alt());
                    buf.writeDouble(p.heading());
                    buf.writeBoolean(p.hasShip());
                    buf.writeVarIntArray(p.keys());
                },
                buf -> new TerminalUiPayload(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean(),
                        buf.readVarInt(), readText(buf), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readBoolean(), buf.readVarIntArray(MAX_KEYS)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ExportDataPayload(BlockPos pos, String snbt) implements CustomPacketPayload {
        public static final Type<ExportDataPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "ap2_export"));
        public static final StreamCodec<FriendlyByteBuf, ExportDataPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeUtf(p.snbt(), 262144);
                },
                buf -> new ExportDataPayload(buf.readBlockPos(), buf.readUtf(262144)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void sendPickVehicle(ServerPlayer player, Autopilot2BlockEntity ap, boolean openUi) {
        PacketDistributor.sendToPlayer(player, new PickVehiclePayload(ap.getBlockPos(), openUi));
    }

    public static void sendOpenUi(ServerPlayer player, Autopilot2BlockEntity ap) {
        sendUi(player, ap, true);
    }

    // never opens a window or the answer to the last refresh brings a closed one back
    private static void sendRefresh(ServerPlayer player, Autopilot2BlockEntity ap) {
        sendUi(player, ap, false);
    }

    private static void sendUi(ServerPlayer player, Autopilot2BlockEntity ap, boolean open) {
        double[] s = ap.uiStatus();
        List<IoRow> ioRows = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : ap.ioTable().entrySet()) {
            ioRows.add(new IoRow(entry.getKey(), entry.getValue()[0] != 0, entry.getValue()[1], entry.getValue()[2],
                    ap.ioLive(entry.getKey())));
        }
        List<ServoRow> servoRows = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : ap.servoTable().entrySet()) {
            servoRows.add(new ServoRow(entry.getKey(), entry.getValue()[0], entry.getValue()[1] != 0,
                    ap.servoLive(entry.getKey())));
        }
        double[] pose = ap.planePose();
        double[] attitude = ap.attitude();
        PacketDistributor.sendToPlayer(player, new UiPayload(ap.getBlockPos(), ap.getMode().ordinal(),
                ap.getWaypoints(), ap.getRunway(), ap.getMaxPitchDeg(), ap.getMaxRollDeg(),
                ap.getMaxYawDeg(), ap.getCruiseSet(), ap.getApproachDist(), ap.getTakeoffClimb(),
                ap.getDropRadius(), ap.isOneWay(), ap.getGroundClearance(),
                ap.isAllowReattack(), ap.getReattackDist(),
                ap.getAttackSpeed(), ap.getDiveAngleDeg(),
                ap.getEndAction(), ap.getLoiterRadius(), ap.isKeepLoaded(),
                ap.getGyroMode(), ap.getGyroRollStatic(), ap.getGyroPitchStatic(),
                ap.getStabClimbFactor(), ap.getTuneAlt(),
                new double[] {ap.getFbwaRollDeg(), ap.getFbwaPitchUpDeg(), ap.getFbwaPitchDownDeg()},
                ap.gainsArray(), ioRows,
                ap.uiPhase(), s[0], s[1], s[2], s[7], (int) s[3], s[4] > 0, s[5] > 0, s[6] > 0,
                s[8] > 0, s[9] > 0, s[10] > 0, pose[0], pose[1], pose[2],
                List.copyOf(ap.tuneLog()), ap.isAllowGoAround(),
                attitude != null ? attitude[0] : Double.NaN, attitude != null ? attitude[1] : Double.NaN,
                ap.getGuidedTarget(), ap.predictedPath(), servoRows, MapWorldId.of(player.getServer()), open));
    }

    public static void sendTerminalUi(ServerPlayer player, TerminalBlockEntity terminal, int openKind) {
        Autopilot2BlockEntity ap = terminal.autopilot();
        if (ap == null) {
            PacketDistributor.sendToPlayer(player, new TerminalUiPayload(terminal.getBlockPos(),
                    openKind, false, 0, Component.empty(), 0, 0, 0, false, new int[0]));
            return;
        }
        double[] s = ap.uiStatus();
        double[] pose = ap.planePose();
        double heading = Double.isNaN(pose[2]) ? 0.0 : Math.toDegrees(pose[2]);
        PacketDistributor.sendToPlayer(player, new TerminalUiPayload(terminal.getBlockPos(), openKind,
                true, ap.getMode().ordinal(), ap.terminalStatus(), s[0], s[1], (heading + 360.0) % 360.0, s[4] > 0,
                ap.boundKeys()));
    }

    // before any world access since getBlockEntity at a client pos can load a chunk
    private static boolean outOfReach(ServerPlayer player, BlockPos pos) {
        try {
            Vec3 world = com.createardunautics.core.SableSpace.toWorld(player.level(), Vec3.atCenterOf(pos));
            return player.position().distanceToSqr(world) > 24.0 * 24.0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static TerminalBlockEntity resolveTerminal(ServerPlayer player, BlockPos pos) {
        if (outOfReach(player, pos)) {
            return null;
        }
        return player.level().getBlockEntity(pos) instanceof TerminalBlockEntity terminal ? terminal : null;
    }

    private static Autopilot2BlockEntity resolve(ServerPlayer player, BlockPos pos) {
        // a terminal's window reaches as far as its terminal while the player stays at it
        BlockPos at = TERMINAL_WINDOW.get(player.getUUID());
        TerminalBlockEntity terminal = at != null ? resolveTerminal(player, at) : null;
        Autopilot2BlockEntity remote = terminal != null ? terminal.autopilot() : null;
        if (remote != null && remote.getBlockPos().equals(pos)) {
            return remote;
        }
        if (outOfReach(player, pos)) {
            return null;
        }
        return player.level().getBlockEntity(pos) instanceof Autopilot2BlockEntity ap ? ap : null;
    }

    @SubscribeEvent
    public static void register(final RegisterPayloadHandlersEvent event) {
        // bump on any payload change so an older peer is refused at login
        final PayloadRegistrar registrar = event.registrar("1.11");

        registrar.playToClient(UiPayload.TYPE, UiPayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.autopilot.client.Ap2ClientHooks.handleUi(payload)));

        registrar.playToClient(PickVehiclePayload.TYPE, PickVehiclePayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.autopilot.client.Ap2ClientHooks.handlePickVehicle(payload)));

        registrar.playToClient(ExportDataPayload.TYPE, ExportDataPayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.autopilot.client.Ap2ClientHooks.handleExport(payload)));

        registrar.playToClient(TerminalUiPayload.TYPE, TerminalUiPayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.autopilot.client.Ap2ClientHooks.handleTerminal(payload)));

        registrar.playToServer(TerminalInputPayload.TYPE, TerminalInputPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (!(context.player() instanceof ServerPlayer player)) {
                        return;
                    }
                    TerminalBlockEntity terminal = resolveTerminal(player, payload.pos());
                    if (terminal == null) {
                        return;
                    }
                    Autopilot2BlockEntity ap = terminal.autopilot();
                    if (ap != null) {
                        ap.pilotInput(payload.climb(), payload.turn(), payload.throttle());
                        ap.pilotKeys(payload.keys());
                        int action = payload.action();
                        ApMode target = TerminalInputPayload.modeOf(action);
                        if (action == TerminalInputPayload.ACTION_DROP) {
                            ap.forceDrop();
                        } else if (action == TerminalInputPayload.ACTION_WINDOW) {
                            TERMINAL_WINDOW.put(player.getUUID(), payload.pos().immutable());
                            if (ap.getVehicle() == null) {
                                sendPickVehicle(player, ap, true);
                            } else {
                                sendOpenUi(player, ap);
                            }
                        } else if (target != null) {
                            ap.setMode(target);
                        }
                    }
                    sendTerminalUi(player, terminal, TerminalUiPayload.OPEN_NONE);
                }));

        registrar.playToServer(SetVehiclePayload.TYPE, SetVehiclePayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.chooseVehicle(VehicleType.byOrdinal(payload.vehicle()));
                            if (payload.openUi() && ap.getVehicle() != null) {
                                sendOpenUi(player, ap);
                            }
                        }
                    }
                }));

        registrar.playToServer(SetModePayload.TYPE, SetModePayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.setMode(ApMode.byOrdinal(payload.mode()));
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(FlyToPayload.TYPE, FlyToPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.flyTo(payload.x(), payload.y(), payload.z());
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(VerifyOnlyPayload.TYPE, VerifyOnlyPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.requestVerifyOnly();
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(SaveRoutePayload.TYPE, SaveRoutePayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.updateRoute(payload.waypoints());
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(SaveParamsPayload.TYPE, SaveParamsPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            ap.updateParams(payload.runway(), payload.maxPitch(), payload.maxRoll(),
                                    payload.maxYaw(), payload.cruiseSet(), payload.approachDist(),
                                    payload.takeoffClimb(), payload.dropRadius(), payload.oneWay(),
                                    payload.groundClearance(), payload.allowReattack(),
                                    payload.reattackDist(), payload.attackSpeed(),
                                    payload.diveAngleDeg(), payload.endAction(),
                                    payload.loiterRadius(), payload.keepLoaded(),
                                    payload.gyroMode(), payload.gyroRollStatic(),
                                    payload.gyroPitchStatic(), payload.stabClimbFactor(),
                                    payload.tuneAlt(), payload.fbwa()[0], payload.fbwa()[1], payload.fbwa()[2],
                                    payload.allowGoAround());
                            ap.updateGainsFromUi(payload.gains());
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(SetIoPayload.TYPE, SetIoPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            if (payload.remove()) {
                                ap.removeIoConf(payload.index());
                            } else {
                                ap.setIoConf(payload.index(), payload.isOutput(), payload.function(),
                                        payload.argument());
                            }
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(SetServoPayload.TYPE, SetServoPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        Autopilot2BlockEntity ap = resolve(player, payload.pos());
                        if (ap != null) {
                            if (payload.remove()) {
                                ap.removeServoConf(payload.index());
                            } else {
                                ap.setServoConf(payload.index(), payload.channel(), payload.reversed());
                            }
                            sendRefresh(player, ap);
                        }
                    }
                }));

        registrar.playToServer(MapTileRequestPayload.TYPE, MapTileRequestPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (!(context.player() instanceof ServerPlayer player)) {
                        return;
                    }
                    int step = payload.step();
                    if (step < 1 || step > 32) {
                        return;
                    }
                    long now = player.serverLevel().getGameTime();
                    long[] budget = MAP_BUDGET.computeIfAbsent(player.getUUID(), u -> new long[2]);
                    if (budget[0] != now) {
                        budget[0] = now;
                        budget[1] = 0;
                    }
                    double span = MapTileBuilder.TILE_SIZE * (double) step;
                    double cx = payload.x0() + span / 2.0;
                    double cz = payload.z0() + span / 2.0;
                    if (++budget[1] > 24 || Math.abs(cx - player.getX()) > 16000 || Math.abs(cz - player.getZ()) > 16000
                            || MapTileBuilder.QUEUED.get() >= MapTileBuilder.MAX_QUEUED) {
                        // still answered because the client counts what it waits for
                        PacketDistributor.sendToPlayer(player, new MapTileDataPayload(payload.x0(), payload.z0(),
                                step, payload.stamp(), TILE_UNCHANGED));
                        return;
                    }
                    net.minecraft.server.level.ServerLevel level = player.serverLevel();
                    java.nio.file.Path regionDir = net.minecraft.world.level.dimension.DimensionType
                            .getStorageFolder(level.dimension(),
                                    player.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT))
                            .resolve("region");
                    net.minecraft.server.MinecraftServer server = player.getServer();
                    MapTileBuilder.QUEUED.incrementAndGet();
                    MapTileBuilder.MAP_POOL.execute(() -> {
                        try {
                            int stamp = MapTileBuilder.stamp(regionDir, payload.x0(), payload.z0(), step);
                            byte[] colors = stamp == payload.stamp() ? TILE_UNCHANGED
                                    : MapTileBuilder.build(regionDir, payload.x0(), payload.z0(), step, stamp);
                            server.execute(() -> {
                                // a tile for the dimension the player has just left is no use in this one
                                if (player.hasDisconnected() || player.serverLevel() != level) {
                                    return;
                                }
                                PacketDistributor.sendToPlayer(player,
                                        new MapTileDataPayload(payload.x0(), payload.z0(), step, stamp, colors));
                            });
                        } catch (Throwable t) {
                            com.createardunautics.core.CrashGuard.rethrowIfFatal(t);
                        } finally {
                            MapTileBuilder.QUEUED.decrementAndGet();
                        }
                    });
                }));

        registrar.playToClient(MapTileDataPayload.TYPE, MapTileDataPayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.autopilot.client.Ap2MapCache.onTileData(payload)));

        registrar.playToServer(ActionPayload.TYPE, ActionPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (!(context.player() instanceof ServerPlayer player)) {
                        return;
                    }
                    Autopilot2BlockEntity ap = resolve(player, payload.pos());
                    if (ap == null) {
                        return;
                    }
                    switch (payload.action()) {
                        case ActionPayload.EXPORT -> PacketDistributor.sendToPlayer(player,
                                new ExportDataPayload(ap.getBlockPos(),
                                        ap.writeConfig(new CompoundTag()).toString()));
                        case ActionPayload.RESET_TUNE -> {
                            ap.resetTune();
                            sendRefresh(player, ap);
                        }
                        case ActionPayload.IMPORT -> {
                            try {
                                CompoundTag tag = TagParser.parseTag(payload.data());
                                ap.importConfig(tag);
                                player.displayClientMessage(Lang.tr("msg.config.imported"), false);
                            } catch (Exception e) {
                                player.displayClientMessage(
                                        Lang.tr("msg.config.import_failed", String.valueOf(e.getMessage())), false);
                            }
                            sendRefresh(player, ap);
                        }
                        default -> sendRefresh(player, ap);
                    }
                }));
    }
}
