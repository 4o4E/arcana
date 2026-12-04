package dev.mcharry.arcana.decor.material.spawnerdecor;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** Stores only an allowlisted visual descriptor, never spawner or entity state. */
public final class HubSpawnerDecorationBlockEntity extends BlockEntity {
    private Optional<HubSpawnerPreview> preview = Optional.empty();

    public HubSpawnerDecorationBlockEntity(BlockPos pos, BlockState state) {
        super(HubSpawnerDecorations.blockEntityType(), pos, state);
    }

    public Optional<HubSpawnerPreview> preview() {
        return preview;
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        preview = input.read(HubSpawnerPreview.NBT_KEY, CompoundTag.CODEC).flatMap(HubSpawnerPreview::decode);
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        preview.ifPresent(value -> output.store(HubSpawnerPreview.NBT_KEY, CompoundTag.CODEC, value.encode()));
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveCustomOnly(registries);
    }
}
