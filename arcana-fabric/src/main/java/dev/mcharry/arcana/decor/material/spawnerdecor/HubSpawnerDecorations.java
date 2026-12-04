package dev.mcharry.arcana.decor.material.spawnerdecor;

import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/** Real, non-ticking hub decoration with the original cage's physical shape but no cage model. */
public final class HubSpawnerDecorations {
    public static final Identifier ID = Identifier.parse("arcana:hub_material/spawner_decoration");
    private static Block block;
    private static BlockEntityType<HubSpawnerDecorationBlockEntity> blockEntityType;

    private HubSpawnerDecorations() {}

    public static void init() {
        if (block != null) throw new IllegalStateException("Hub spawner decoration registered twice");
        var key = ResourceKey.create(Registries.BLOCK, ID);
        // Retain the donor's collision, selection, support, breaking and light behavior; do not
        // register a BlockItem or inherit any spawner logic. The map supplies the preview data.
        block = Registry.register(BuiltInRegistries.BLOCK, key, new DecorationBlock(
                Block.Properties.ofFullCopy(Blocks.SPAWNER).setId(key).noLootTable()));
        blockEntityType = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ID,
                FabricBlockEntityTypeBuilder.create(HubSpawnerDecorationBlockEntity::new, block)
                        .canPotentiallyExecuteCommands(false).build());
    }

    public static Block block() {
        return block;
    }

    public static BlockEntityType<HubSpawnerDecorationBlockEntity> blockEntityType() {
        return blockEntityType;
    }

    private static final class DecorationBlock extends Block implements EntityBlock {
        private DecorationBlock(Properties properties) {
            super(properties);
        }

        @Override
        public HubSpawnerDecorationBlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return new HubSpawnerDecorationBlockEntity(pos, state);
        }
    }
}
