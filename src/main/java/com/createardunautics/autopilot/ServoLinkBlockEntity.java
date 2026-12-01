package com.createardunautics.autopilot;

import com.createardunautics.core.CrashGuard;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.schematic.SubLevelSchematicSerializationContext;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Marker in a control surface body that relays physics substeps to its servo
 */
public class ServoLinkBlockEntity extends BlockEntity implements BlockEntitySubLevelActor {

    private static final Set<ServoLinkBlockEntity> LIVE = ConcurrentHashMap.newKeySet();

    private BlockPos parentPos;
    private Direction side;
    // last found on the main thread since the physics substep must not touch the world
    private volatile ServoControllerBlockEntity parent;

    public ServoLinkBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.AP_SERVO_LINK_BLOCK_ENTITY.get(), pos, state);
    }

    static Iterable<ServoLinkBlockEntity> live() {
        return LIVE;
    }

    public BlockPos getParentPos() {
        return parentPos;
    }

    public Direction getSide() {
        return side;
    }

    public void setParent(BlockPos parentPos, Direction side) {
        this.parentPos = parentPos;
        this.side = side;
        this.parent = null;
        setChanged();
    }

    // never loads a chunk since a stale position must not drag one in
    private ServoControllerBlockEntity findParent() {
        if (parentPos == null || side == null || level == null || !level.isLoaded(parentPos)) {
            return null;
        }
        return level.getBlockEntity(parentPos) instanceof ServoControllerBlockEntity servo ? servo : null;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) {
            LIVE.add(this);
        }
    }

    @Override
    public void onChunkUnloaded() {
        LIVE.remove(this);
        super.onChunkUnloaded();
    }

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        try {
            ServoControllerBlockEntity servo = parent;
            if (servo != null && side != null && !servo.isRemoved()) {
                servo.bearingPhysicsTick(side, subLevel);
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
            CrashGuard.report("servo link physics relay", "-", t);
        }
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        try {
            ServoControllerBlockEntity servo = findParent();
            parent = servo;
            if (servo != null) {
                servo.linkReport(side, worldPosition, subLevel);
            }
        } catch (Throwable t) {
            CrashGuard.rethrowIfFatal(t);
        }
    }

    @Override
    public void setRemoved() {
        LIVE.remove(this);
        if (level != null && !level.isClientSide) {
            ServoControllerBlockEntity servo = findParent();
            if (servo != null) {
                servo.onLinkLost(side, worldPosition);
            }
        }
        super.setRemoved();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        SubLevelSchematicSerializationContext print = SubLevelSchematicSerializationContext.getCurrentContext();
        if (print != null && print.getType() == SubLevelSchematicSerializationContext.Type.SAVE) {
            SubLevel hull = parentPos != null && level != null ? Sable.HELPER.getContaining(level, parentPos) : null;
            SubLevelSchematicSerializationContext.SchematicMapping mapping = hull != null ? print.getMapping(hull) : null;
            if (mapping != null) {
                tag.putUUID("PrintParent", mapping.newUUID());
                tag.put("PrintParentPos", NbtUtils.writeBlockPos(mapping.transform().apply(parentPos)));
            }
        } else if (parentPos != null) {
            tag.put("ParentPos", NbtUtils.writeBlockPos(parentPos));
        }
        if (side != null) {
            tag.putInt("Side", side.get3DDataValue());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        parentPos = NbtUtils.readBlockPos(tag, "ParentPos").orElse(null);
        if (tag.hasUUID("PrintParent")) {
            SubLevelSchematicSerializationContext print = SubLevelSchematicSerializationContext.getCurrentContext();
            SubLevelSchematicSerializationContext.SchematicMapping mapping =
                    print != null && print.getType() == SubLevelSchematicSerializationContext.Type.PLACE
                            ? print.getMapping(tag.getUUID("PrintParent")) : null;
            // outside its print the position means nothing so the servo finds it by where it stands
            parentPos = mapping == null ? null
                    : NbtUtils.readBlockPos(tag, "PrintParentPos").map(pos -> mapping.transform().apply(pos)).orElse(null);
        }
        side = tag.contains("Side") ? Direction.from3DDataValue(tag.getInt("Side")) : null;
        parent = null;
    }
}
