package com.createardunautics.remoteview;

import com.createardunautics.core.Lang;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Monitor binding of a camera id and the craft it was on since copies share the id
 */
public class RemoteMonitorBlockEntity extends BlockEntity {

    private UUID bound;
    private UUID boundCraft;

    public RemoteMonitorBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.REMOTE_MONITOR_BLOCK_ENTITY.get(), pos, state);
    }

    public void setBound(UUID id, UUID craft) {
        bound = id;
        boundCraft = craft;
        setChanged();
    }

    public UUID getBound() {
        return bound;
    }

    public RemoteCameraBlockEntity camera() {
        return RemoteCameraRegistry.getRemote(bound, boundCraft, this);
    }

    public Component statusLine() {
        return Lang.tr(bound == null ? "status.monitor.unbound" : "status.no_connection");
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (bound != null) {
            tag.putUUID("CamBound", bound);
        }
        if (boundCraft != null) {
            tag.putUUID("CamBoundCraft", boundCraft);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        bound = tag.hasUUID("CamBound") ? tag.getUUID("CamBound") : null;
        boundCraft = tag.hasUUID("CamBoundCraft") ? tag.getUUID("CamBoundCraft") : null;
    }
}
