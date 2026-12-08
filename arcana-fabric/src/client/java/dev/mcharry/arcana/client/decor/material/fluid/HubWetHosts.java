package dev.mcharry.arcana.client.decor.material.fluid;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;

/** Contained source-water appearances, keyed by exact registered block states rather than a fluid tag. */
final class HubWetHosts {
    private HubWetHosts() {}

    static boolean contains(BlockState state) {
        return state.hasProperty(WATERLOGGED) && States.WET.contains(state);
    }

    // First tessellation is after the registrars and state caches are ready. The set is then immutable.
    private static final class States {
        private static final Set<BlockState> WET = collect();

        private static Set<BlockState> collect() {
            Set<BlockState> result = Collections.newSetFromMap(new IdentityHashMap<>());
            var water = Fluids.WATER.getSource(false);
            // Sea pickles are registered in HubExtendedBlocks. Kelp and seagrass only have vanilla IDs;
            // their ability to grow in Arcana free water does not make them Arcana hosts.
            for (var sources : List.of(HubMaterialBlocks.sources(), HubMaterialBlockEntities.sources(),
                    HubMaterialFixtures.sources(), HubMaterialUtilities.sources(), HubMaterialBarrier.sources(),
                    HubExtendedBlocks.sources(), HubRestoredBlocks.sources())) {
                sources.forEach((id, vanilla) -> {
                    if (!id.getNamespace().equals("arcana") || !(vanilla instanceof SimpleWaterloggedBlock)) return;
                    var target = BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
                    if (target == vanilla || !(target instanceof SimpleWaterloggedBlock)
                            || !sameProperties(target, vanilla)) return;
                    for (var state : target.getStateDefinition().getPossibleStates()) {
                        if (state.getFluidState() == water && validWetState(state)
                                && vanilla.withPropertiesOf(state).getFluidState() == water) result.add(state);
                    }
                });
            }
            return Collections.unmodifiableSet(result);
        }
    }

    private static boolean sameProperties(Block host, Block vanilla) {
        var definition = host.getStateDefinition();
        var original = vanilla.getStateDefinition().getProperties();
        // withPropertiesOf can otherwise silently supply defaults or skip fields.
        return definition.getProperties().size() == original.size()
                && original.stream().allMatch(property -> definition.getProperty(property.getName()) == property);
    }

    private static boolean validWetState(BlockState state) {
        if (!state.hasProperty(WATERLOGGED) || !state.getValue(WATERLOGGED)) return false;
        // These contradictory state products still report source water, but native placement never creates them.
        return switch (state.getBlock()) {
            case SlabBlock slab -> state.getValue(SlabBlock.TYPE) != SlabType.DOUBLE;
            case CampfireBlock campfire -> !state.getValue(CampfireBlock.LIT);
            default -> true;
        };
    }
}
