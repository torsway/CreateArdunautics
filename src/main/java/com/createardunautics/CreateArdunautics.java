package com.createardunautics;

import com.createardunautics.autopilot.ApLinkerItem;
import com.createardunautics.autopilot.ApShipKeeper;
import com.createardunautics.autopilot.Autopilot2Block;
import com.createardunautics.autopilot.Autopilot2BlockEntity;
import com.createardunautics.autopilot.AutopilotRegistry;
import com.createardunautics.autopilot.ControlChannel;
import com.createardunautics.autopilot.FlightTelemetry;
import com.createardunautics.autopilot.IoBlock;
import com.createardunautics.autopilot.IoBlockEntity;
import com.createardunautics.autopilot.MapRegionReader;
import com.createardunautics.autopilot.MapTileBuilder;
import com.createardunautics.autopilot.ServoControllerBlock;
import com.createardunautics.autopilot.ServoControllerBlockEntity;
import com.createardunautics.autopilot.ServoLinkBlock;
import com.createardunautics.autopilot.ServoLinkBlockEntity;
import com.createardunautics.autopilot.TerminalBlock;
import com.createardunautics.autopilot.TerminalBlockEntity;
import com.createardunautics.autopilot.TerrainOracle;
import com.createardunautics.autopilot.ThrottleControllerBlock;
import com.createardunautics.autopilot.ThrottleControllerBlockEntity;
import com.createardunautics.core.CrashGuard;
import com.createardunautics.remoteview.RemoteCameraBlock;
import com.createardunautics.remoteview.RemoteCameraBlockEntity;
import com.createardunautics.remoteview.RemoteMonitorBlock;
import com.createardunautics.remoteview.RemoteMonitorBlockEntity;
import com.createardunautics.remoteview.client.RemoteViewCameraEntity;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

/**
 * ArduPilot-style autopilot for Create Aeronautics aircraft
 */
@Mod(CreateArdunautics.MODID)
public class CreateArdunautics {

    public static final String MODID = "createardunautics";
    public static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MODID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MODID);
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MODID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);

    public static final DeferredBlock<Block> AUTOPILOT2_BLOCK = BLOCKS.register("autopilot_mk2",
            () -> new Autopilot2Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    .strength(1.5F)
                    .noOcclusion()));

    public static final DeferredItem<BlockItem> AUTOPILOT2_ITEM =
            ITEMS.registerSimpleBlockItem("autopilot_mk2", AUTOPILOT2_BLOCK);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<Autopilot2BlockEntity>>
            AUTOPILOT2_BLOCK_ENTITY = BLOCK_ENTITIES.register("autopilot_mk2",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new Autopilot2BlockEntity(
                                    CreateArdunautics.AUTOPILOT2_BLOCK_ENTITY.get(), pos, state),
                            AUTOPILOT2_BLOCK.get()
                    ).build(null));

    // axis and polarity come from a row in the autopilot's IO tab
    public static final DeferredBlock<Block> AP_SERVO = BLOCKS.register("ap_servo",
            () -> new ServoControllerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(1.5F).noOcclusion(), null));

    public static final DeferredItem<BlockItem> AP_SERVO_ITEM =
            ITEMS.registerSimpleBlockItem("ap_servo", AP_SERVO);

    // fixed-axis servos stay registered so placed ones keep working but are not handed out
    public static final DeferredBlock<Block> AP_SERVO_PITCH = BLOCKS.register("ap_servo_pitch",
            () -> new ServoControllerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(1.5F).noOcclusion(),
                    ControlChannel.PITCH));

    public static final DeferredBlock<Block> AP_SERVO_ROLL = BLOCKS.register("ap_servo_roll",
            () -> new ServoControllerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(1.5F).noOcclusion(),
                    ControlChannel.ROLL));

    public static final DeferredBlock<Block> AP_SERVO_YAW = BLOCKS.register("ap_servo_yaw",
            () -> new ServoControllerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(1.5F).noOcclusion(),
                    ControlChannel.YAW));

    public static final DeferredItem<BlockItem> AP_SERVO_PITCH_ITEM =
            ITEMS.registerSimpleBlockItem("ap_servo_pitch", AP_SERVO_PITCH);
    public static final DeferredItem<BlockItem> AP_SERVO_ROLL_ITEM =
            ITEMS.registerSimpleBlockItem("ap_servo_roll", AP_SERVO_ROLL);
    public static final DeferredItem<BlockItem> AP_SERVO_YAW_ITEM =
            ITEMS.registerSimpleBlockItem("ap_servo_yaw", AP_SERVO_YAW);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ServoControllerBlockEntity>>
            SERVO_CONTROLLER_BLOCK_ENTITY = BLOCK_ENTITIES.register("ap_servo",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new ServoControllerBlockEntity(
                                    CreateArdunautics.SERVO_CONTROLLER_BLOCK_ENTITY.get(), pos, state),
                            AP_SERVO.get(), AP_SERVO_PITCH.get(), AP_SERVO_ROLL.get(), AP_SERVO_YAW.get()
                    ).build(null));

    // marker placed in an assembled control surface so the servo finds that body again
    public static final DeferredBlock<Block> AP_SERVO_LINK = BLOCKS.register("ap_servo_link",
            () -> new ServoLinkBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(2.0F).noOcclusion().noCollission()));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ServoLinkBlockEntity>>
            AP_SERVO_LINK_BLOCK_ENTITY = BLOCK_ENTITIES.register("ap_servo_link",
                    () -> BlockEntityType.Builder.of(
                            ServoLinkBlockEntity::new, AP_SERVO_LINK.get()).build(null));

    public static final DeferredBlock<Block> AP_THROTTLE = BLOCKS.register("ap_throttle",
            () -> new ThrottleControllerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_RED).strength(1.5F).noOcclusion()));

    public static final DeferredItem<BlockItem> AP_THROTTLE_ITEM =
            ITEMS.registerSimpleBlockItem("ap_throttle", AP_THROTTLE);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ThrottleControllerBlockEntity>>
            THROTTLE_CONTROLLER_BLOCK_ENTITY = BLOCK_ENTITIES.register("ap_throttle",
                    () -> BlockEntityType.Builder.of(
                            ThrottleControllerBlockEntity::new, AP_THROTTLE.get()).build(null));

    public static final DeferredBlock<Block> AP_IO = BLOCKS.register("ap_io",
            () -> new IoBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_YELLOW).strength(1.5F).noOcclusion()));

    public static final DeferredItem<BlockItem> AP_IO_ITEM =
            ITEMS.registerSimpleBlockItem("ap_io", AP_IO);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<IoBlockEntity>>
            AP_IO_BLOCK_ENTITY = BLOCK_ENTITIES.register("ap_io",
                    () -> BlockEntityType.Builder.of(
                            IoBlockEntity::new, AP_IO.get()).build(null));

    public static final DeferredBlock<Block> AP_TERMINAL = BLOCKS.register("ap_terminal",
            () -> new TerminalBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.TERRACOTTA_BROWN).strength(1.5F).noOcclusion()));

    public static final DeferredItem<BlockItem> AP_TERMINAL_ITEM =
            ITEMS.registerSimpleBlockItem("ap_terminal", AP_TERMINAL);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<TerminalBlockEntity>>
            AP_TERMINAL_BLOCK_ENTITY = BLOCK_ENTITIES.register("ap_terminal",
                    () -> BlockEntityType.Builder.of(
                            TerminalBlockEntity::new, AP_TERMINAL.get()).build(null));

    public static final DeferredItem<Item> AP_LINKER_ITEM = ITEMS.register("ap_linker",
            () -> new ApLinkerItem(new Item.Properties().stacksTo(1)));

    public static final DeferredBlock<Block> REMOTE_CAMERA = BLOCKS.register("remote_camera",
            () -> new RemoteCameraBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_GRAY).strength(1.5F).noOcclusion()));

    public static final DeferredItem<BlockItem> REMOTE_CAMERA_ITEM =
            ITEMS.registerSimpleBlockItem("remote_camera", REMOTE_CAMERA);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<RemoteCameraBlockEntity>>
            REMOTE_CAMERA_BLOCK_ENTITY = BLOCK_ENTITIES.register("remote_camera",
                    () -> BlockEntityType.Builder.of(
                            RemoteCameraBlockEntity::new, REMOTE_CAMERA.get()).build(null));

    public static final DeferredBlock<Block> REMOTE_MONITOR = BLOCKS.register("remote_monitor",
            () -> new RemoteMonitorBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL).strength(2.0F).noOcclusion()));

    public static final DeferredItem<BlockItem> REMOTE_MONITOR_ITEM =
            ITEMS.registerSimpleBlockItem("remote_monitor", REMOTE_MONITOR);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<RemoteMonitorBlockEntity>>
            REMOTE_MONITOR_BLOCK_ENTITY = BLOCK_ENTITIES.register("remote_monitor",
                    () -> BlockEntityType.Builder.of(
                            RemoteMonitorBlockEntity::new, REMOTE_MONITOR.get()).build(null));

    public static final DeferredHolder<EntityType<?>, EntityType<RemoteViewCameraEntity>>
            REMOTE_VIEW_CAMERA = ENTITIES.register("remote_view_camera",
                    () -> EntityType.Builder.<RemoteViewCameraEntity>of(
                                    RemoteViewCameraEntity::new, MobCategory.MISC)
                            .sized(0.1F, 0.1F)
                            // zero eye height or Camera.setup lifts the picture above the lens
                            .eyeHeight(0.0F)
                            .noSave()
                            .clientTrackingRange(0)
                            .build("remote_view_camera"));

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB =
            CREATIVE_MODE_TABS.register("main", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup." + MODID))
                    .icon(() -> AUTOPILOT2_ITEM.get().getDefaultInstance())
                    .displayItems((parameters, output) -> {
                        output.accept(AUTOPILOT2_ITEM.get());
                        output.accept(AP_SERVO_ITEM.get());
                        output.accept(AP_THROTTLE_ITEM.get());
                        output.accept(AP_IO_ITEM.get());
                        output.accept(AP_TERMINAL_ITEM.get());
                        output.accept(AP_LINKER_ITEM.get());
                        output.accept(REMOTE_CAMERA_ITEM.get());
                        output.accept(REMOTE_MONITOR_ITEM.get());
                    })
                    .build());

    public CreateArdunautics(IEventBus modEventBus, ModContainer modContainer) {
        // old gyro controllers placed or carried turn into IO blocks
        ResourceLocation gyro = ResourceLocation.fromNamespaceAndPath(MODID, "ap_gyro");
        ResourceLocation io = ResourceLocation.fromNamespaceAndPath(MODID, "ap_io");
        BLOCKS.addAlias(gyro, io);
        ITEMS.addAlias(gyro, io);
        BLOCK_ENTITIES.addAlias(gyro, io);

        BLOCKS.register(modEventBus);
        ITEMS.register(modEventBus);
        ENTITIES.register(modEventBus);
        BLOCK_ENTITIES.register(modEventBus);
        CREATIVE_MODE_TABS.register(modEventBus);

        modEventBus.addListener(CrashGuard::activate);

        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> {
            AutopilotRegistry.clearAll();
            // heights cached by dimension key would fly the next world over this one's hills
            TerrainOracle.clear();
            MapTileBuilder.clear();
            MapRegionReader.clear();
            FlightTelemetry.stop();
        });

        if (ModList.get().isLoaded("sable")) {
            // early because the force-load ticket type must exist before saved tickets load
            ApShipKeeper.init();
        }
    }
}
