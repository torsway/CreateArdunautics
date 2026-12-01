package com.createardunautics.remoteview;

import com.createardunautics.CreateArdunautics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Camera feed as a pose stream because entity tracking never reaches a far viewer
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID)
public final class RemoteViewNetworking {

    private RemoteViewNetworking() {
    }

    /** Client to server start or stop looking through the monitor at pos */
    public record ViewRequestPayload(BlockPos pos, boolean start) implements CustomPacketPayload {
        public static final Type<ViewRequestPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "rv_req"));
        public static final StreamCodec<FriendlyByteBuf, ViewRequestPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBlockPos(p.pos());
                    buf.writeBoolean(p.start());
                },
                buf -> new ViewRequestPayload(buf.readBlockPos(), buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to client one frame of the feed or its end when not active
     */
    public record ViewFeedPayload(boolean active, long tick, double x, double y, double z, float yaw, float pitch,
                                  String status, Anchor anchor, Horizon horizon) implements CustomPacketPayload {
        public static final Type<ViewFeedPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(CreateArdunautics.MODID, "rv_feed"));
        public static final StreamCodec<FriendlyByteBuf, ViewFeedPayload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBoolean(p.active());
                    buf.writeVarLong(p.tick());
                    buf.writeDouble(p.x());
                    buf.writeDouble(p.y());
                    buf.writeDouble(p.z());
                    buf.writeFloat(p.yaw());
                    buf.writeFloat(p.pitch());
                    buf.writeUtf(p.status(), 128);
                    buf.writeBoolean(p.anchor() != null);
                    if (p.anchor() != null) {
                        Anchor a = p.anchor();
                        buf.writeUUID(a.craft());
                        buf.writeDouble(a.eyeX());
                        buf.writeDouble(a.eyeY());
                        buf.writeDouble(a.eyeZ());
                        buf.writeDouble(a.lookX());
                        buf.writeDouble(a.lookY());
                        buf.writeDouble(a.lookZ());
                    }
                    buf.writeBoolean(p.horizon() != null);
                    if (p.horizon() != null) {
                        Horizon h = p.horizon();
                        buf.writeUUID(h.craft());
                        buf.writeByte(h.nose());
                        buf.writeBoolean(h.live());
                        buf.writeFloat(h.roll());
                        buf.writeFloat(h.pitch());
                    }
                },
                buf -> {
                    boolean active = buf.readBoolean();
                    long tick = buf.readVarLong();
                    double x = buf.readDouble();
                    double y = buf.readDouble();
                    double z = buf.readDouble();
                    float yaw = buf.readFloat();
                    float pitch = buf.readFloat();
                    String status = buf.readUtf(128);
                    Anchor anchor = buf.readBoolean()
                            ? new Anchor(buf.readUUID(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                    buf.readDouble(), buf.readDouble(), buf.readDouble())
                            : null;
                    Horizon horizon = buf.readBoolean()
                            ? new Horizon(buf.readUUID(), buf.readByte(), buf.readBoolean(), buf.readFloat(), buf.readFloat())
                            : null;
                    return new ViewFeedPayload(active, tick, x, y, z, yaw, pitch, status, anchor, horizon);
                });

        public static ViewFeedPayload ended() {
            return new ViewFeedPayload(false, 0L, 0, 0, 0, 0, 0, "", null, null);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** The camera's craft and its eye and look in that craft's plot */
    public record Anchor(java.util.UUID craft, double eyeX, double eyeY, double eyeZ,
                         double lookX, double lookY, double lookZ) {
    }

    /**
     * Attitude of the camera craft's autopilot in radians with roll right and pitch up positive
     */
    public record Horizon(java.util.UUID craft, int nose, boolean live, float roll, float pitch) {
    }

    @SubscribeEvent
    public static void register(final RegisterPayloadHandlersEvent event) {
        // raise the version when a payload changes so an older peer is refused at login
        final PayloadRegistrar registrar = event.registrar("1.1");

        registrar.playToServer(ViewRequestPayload.TYPE, ViewRequestPayload.CODEC, (payload, context) ->
                context.enqueueWork(() -> {
                    if (!(context.player() instanceof ServerPlayer player)) {
                        return;
                    }
                    if (payload.start()) {
                        RemoteViewServer.start(player, payload.pos());
                    } else {
                        RemoteViewServer.stop(player, false);
                    }
                }));

        registrar.playToClient(ViewFeedPayload.TYPE, ViewFeedPayload.CODEC, (payload, context) ->
                context.enqueueWork(() ->
                        com.createardunautics.remoteview.client.RemoteViewClient.acceptFeed(payload)));
    }
}
