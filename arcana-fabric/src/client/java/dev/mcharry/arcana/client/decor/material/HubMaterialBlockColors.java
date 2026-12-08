package dev.mcharry.arcana.client.decor.material;

import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPlants;
import dev.mcharry.arcana.decor.material.sample.HubMaterialSamples;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import dev.mcharry.arcana.decor.material.surface.HubMaterialSurfaces;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import java.util.List;
import java.util.Set;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

public final class HubMaterialBlockColors {
    private HubMaterialBlockColors() {}

    public static void register(BlockColors colors) {
        for (var sources : List.of(HubMaterialBlocks.sources(), HubMaterialBlockEntities.sources(),
                HubMaterialSurfaces.sources(), HubMaterialCircuits.sources(), HubMaterialFixtures.sources(),
                HubMaterialPlants.sources(), HubMaterialSamples.sources(), HubMaterialSaplings.sources(),
                HubMaterialFluids.sources(), HubMaterialBarrier.sources(), HubMaterialUtilities.sources())) {
            sources.forEach((id, source) -> {
                var tints = colors.getTintSources(source.defaultBlockState());
                if (tints.isEmpty()) return;
                var target = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow();
                colors.register(tints.stream().<BlockTintSource>map(tint -> new NativeTint(source, tint)).toList(), target);
            });
        }
    }

    // Reuse the original block's tint layers without flattening power, age, or biome-dependent colors.
    private record NativeTint(Block source, BlockTintSource tint) implements BlockTintSource {
        @Override
        public int color(BlockState state) {
            return tint.color(source.withPropertiesOf(state));
        }

        @Override
        public int colorInWorld(BlockState state, BlockAndTintGetter world, BlockPos pos) {
            return tint.colorInWorld(source.withPropertiesOf(state), world, pos);
        }

        @Override
        public int colorAsTerrainParticle(BlockState state, BlockAndTintGetter world, BlockPos pos) {
            return tint.colorAsTerrainParticle(source.withPropertiesOf(state), world, pos);
        }

        @Override
        public Set<Property<?>> relevantProperties() {
            return tint.relevantProperties();
        }
    }
}
