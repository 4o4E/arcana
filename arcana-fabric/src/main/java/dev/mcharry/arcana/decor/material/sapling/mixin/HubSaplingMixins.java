package dev.mcharry.arcana.decor.material.sapling.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.datafixers.util.Pair;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.grower.TreeGrower;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

final class HubSaplingMixins {
    private HubSaplingMixins() {}

    @Mixin(TreeGrower.class)
    abstract static class MixedSpruce {
        @WrapOperation(method = "isTwoByTwoSapling", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"), allow = 1)
        private static boolean arcana$allowMixedSpruceOnly(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSaplings.isMixedSpruceSapling(state, expected);
        }

        @WrapOperation(method = "growTree", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/feature/Feature;place(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"),
            slice = @Slice(from = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/grower/TreeGrower;removeSaplings(Lnet/minecraft/server/level/ServerLevel;Ljava/util/List;)V"),
                to = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/world/level/block/grower/TreeGrower;resetSaplings(Lnet/minecraft/server/level/ServerLevel;Ljava/util/List;)V")),
            allow = 1)
        private boolean arcana$placeSelectedMixedMegaTree(Feature chosen, WorldGenLevel world, ChunkGenerator generator,
                RandomSource random, BlockPos origin, Operation<Boolean> original,
                @Local(index = 6) ResourceKey<Feature> megaFeatureKey,
                @Local(index = 11) List<Pair<BlockState, BlockPos>> footprint) {
            // Arcana's own grower is already using the private keys. For a vanilla trigger,
            // use only the original snapshot from native selection, not the now-cleared cells.
            if ((Object) this == TreeGrower.SPRUCE && world instanceof ServerLevel level && footprint.size() == 4) {
                var privateKey = HubMaterialSaplings.privateMegaFeature(megaFeatureKey);
                if (privateKey != null && footprint.stream().anyMatch(pair -> HubMaterialSaplings.isArcanaSpruce(pair.getFirst()))
                    && footprint.stream().allMatch(pair -> pair.getFirst().is(Blocks.SPRUCE_SAPLING)
                        || HubMaterialSaplings.isArcanaSpruce(pair.getFirst()))) {
                    var feature = level.registryAccess().lookupOrThrow(Registries.FEATURE).get(privateKey);
                    // A missing private key must not consume the seedlings or silently produce
                    // a vanilla tree. Native false-result handling restores their exact states.
                    if (feature.isEmpty()) return false;
                    chosen = feature.get().value();
                }
            }
            return original.call(chosen, world, generator, random, origin);
        }
    }

    @Mixin(DataComponentInitializers.class)
    abstract static class ItemComponents {
        @ModifyExpressionValue(method = "build", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/component/DataComponentInitializers;runInitializers(Lnet/minecraft/core/HolderLookup$Provider;)Ljava/util/Map;"))
        private Map<ResourceKey<?>, DataComponentMap.Builder> arcana$copyNativeSaplingComponents(
                Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
            if ((Object) this == BuiltInRegistries.DATA_COMPONENT_INITIALIZERS) HubMaterialSaplings.copyNativeItemComponents(pending);
            return pending;
        }
    }
}
