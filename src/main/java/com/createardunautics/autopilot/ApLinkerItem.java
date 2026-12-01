package com.createardunautics.autopilot;

import com.createardunautics.core.Lang;
import com.createardunautics.remoteview.RemoteCameraBlock;
import com.createardunautics.remoteview.RemoteCameraBlockEntity;
import com.createardunautics.remoteview.RemoteMonitorBlockEntity;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Linking cable that stores an autopilot or camera and rebinds placed blocks to it
 */
public class ApLinkerItem extends Item {

    public ApLinkerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        BlockEntity be = context.getLevel().getBlockEntity(context.getClickedPos());
        if (!(be instanceof Autopilot2BlockEntity || be instanceof RemoteCameraBlockEntity
                || be instanceof RemoteMonitorBlockEntity || be instanceof ServoControllerBlockEntity
                || be instanceof ThrottleControllerBlockEntity || be instanceof IoBlockEntity
                || be instanceof TerminalBlockEntity)) {
            return InteractionResult.PASS;
        }
        if (context.getLevel().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        Component message;
        if (be instanceof Autopilot2BlockEntity ap) {
            Autopilot2Block.writeBinding(tag, ap);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            message = Lang.tr("msg.cable.stored");
        } else if (be instanceof RemoteCameraBlockEntity camera) {
            RemoteCameraBlock.writeBinding(tag, camera);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            message = Lang.tr("msg.cable.stored_camera");
        } else if (be instanceof RemoteMonitorBlockEntity monitor) {
            message = bindMonitor(monitor, tag);
        } else {
            message = bindController(be, tag);
        }
        Player player = context.getPlayer();
        if (player != null) {
            player.displayClientMessage(message, true);
        }
        return InteractionResult.CONSUME;
    }

    private static Component bindMonitor(RemoteMonitorBlockEntity monitor, CompoundTag tag) {
        if (!tag.hasUUID(RemoteCameraBlock.BIND_KEY)) {
            return Lang.tr("msg.cable.camera_first");
        }
        monitor.setBound(tag.getUUID(RemoteCameraBlock.BIND_KEY), RemoteCameraBlock.boundCraft(tag));
        MutableComponent message = Lang.tr("msg.camera.monitor_bound");
        return monitor.camera() != null ? message : message.append(Lang.tr("msg.cable.camera_missing"));
    }

    private static Component bindController(BlockEntity be, CompoundTag tag) {
        if (!tag.hasUUID(Autopilot2Block.BIND_KEY)) {
            return Lang.tr("msg.cable.autopilot_first");
        }
        java.util.UUID apId = tag.getUUID(Autopilot2Block.BIND_KEY);
        String bound;
        boolean found = AutopilotRegistry.get(apId) != null;
        if (be instanceof ServoControllerBlockEntity servo) {
            servo.setBound(apId);
            bound = "msg.cable.bound.servo";
        } else if (be instanceof ThrottleControllerBlockEntity throttle) {
            throttle.setBound(apId);
            bound = "msg.cable.bound.throttle";
        } else if (be instanceof IoBlockEntity io) {
            io.setBound(apId);
            bound = "msg.cable.bound.io";
        } else {
            TerminalBlockEntity terminal = (TerminalBlockEntity) be;
            terminal.setBound(apId, Autopilot2Block.boundCraft(tag));
            bound = "msg.cable.bound.terminal";
            found = terminal.autopilot() != null;
        }
        MutableComponent message = Lang.tr(bound);
        return found ? message : message.append(Lang.tr("msg.cable.autopilot_missing"));
    }
}
