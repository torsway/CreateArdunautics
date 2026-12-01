package com.createardunautics.autopilot;

import com.createardunautics.core.Lang;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Remote control terminal that holds only its binding to an autopilot and its craft
 */
public class TerminalBlockEntity extends BlockEntity {

    private UUID bound;
    private UUID boundCraft;

    public TerminalBlockEntity(BlockPos pos, BlockState state) {
        super(com.createardunautics.CreateArdunautics.AP_TERMINAL_BLOCK_ENTITY.get(), pos, state);
    }

    public void setBound(UUID id, UUID craft) {
        bound = id;
        boundCraft = craft;
        setChanged();
    }

    public UUID getBound() {
        return bound;
    }

    public Autopilot2BlockEntity autopilot() {
        return AutopilotRegistry.getRemote(bound, boundCraft, this);
    }

    public Component statusLine() {
        return Lang.tr(bound == null ? "status.terminal.unbound" : "status.no_connection");
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (bound != null) {
            tag.putUUID("ApBound", bound);
        }
        if (boundCraft != null) {
            tag.putUUID("ApBoundCraft", boundCraft);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        bound = tag.hasUUID("ApBound") ? tag.getUUID("ApBound") : null;
        boundCraft = tag.hasUUID("ApBoundCraft") ? tag.getUUID("ApBoundCraft") : null;
    }
}
