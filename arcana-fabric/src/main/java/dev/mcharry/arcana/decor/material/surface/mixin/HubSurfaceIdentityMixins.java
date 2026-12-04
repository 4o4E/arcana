package dev.mcharry.arcana.decor.material.surface.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.surface.HubMaterialSurfaces;
import net.minecraft.core.BlockPos;
import net.minecraft.references.BlockItemIds;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Bridge only native singleton comparisons which would otherwise ignore the corresponding variant. */
final class HubSurfaceIdentityMixins {
    private static final String IS_BLOCK = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubSurfaceIdentityMixins() {}

    @Mixin(Biome.class)
    static abstract class SnowInBiome {
        @WrapOperation(method = "shouldSnow", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$allowExistingSnow(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSurfaces.isSurfaceOf(state, Blocks.SNOW);
        }
    }

    @Mixin(ServerLevel.class)
    static abstract class SnowInPrecipitation {
        @WrapOperation(method = "tickPrecipitation", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$accumulateExistingSnow(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSurfaces.isSurfaceOf(state, Blocks.SNOW);
        }
    }

    @Mixin(SnowLayerBlock.class)
    static abstract class SnowSupport {
        @WrapOperation(method = "canSurvive", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$allowFullMixedSnowLayer(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSurfaces.sameFamily(state, expected);
        }
    }

    @Mixin(HugeMushroomBlock.class)
    static abstract class MushroomFaces {
        @WrapOperation(method = {"getStateForPlacement", "updateShape"}, at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$joinSameCapFamily(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSurfaces.sameFamily(state, expected);
        }
    }

    @Mixin(FrostedIceBlock.class)
    static abstract class FrostNeighbors {
        @WrapOperation(method = {"neighborChanged", "fewerNeigboursThan", "tick"},
            at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$joinSameFrostFamily(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialSurfaces.sameFamily(state, expected);
        }

        @WrapOperation(method = "tick", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/server/level/ServerLevel;scheduleTick(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;I)V"))
        private void arcana$scheduleActualAdjacentFrost(ServerLevel level, BlockPos pos, Block self, int delay,
                                                      Operation<Void> original) {
            // This call follows a successful neighbor test and an age-only (not a water) transition.
            BlockState neighbor = level.getBlockState(pos);
            original.call(level, pos, HubMaterialSurfaces.sameFamily(neighbor, self) ? neighbor.getBlock() : self, delay);
        }
    }

    @Mixin(AttachedStemBlock.class)
    static abstract class MelonStem {
        @WrapOperation(method = "updateShape", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Lnet/minecraft/resources/ResourceKey;)Z"))
        private boolean arcana$retainAttachmentToMelonSurface(BlockState state, ResourceKey<Block> expected,
                                                             Operation<Boolean> original) {
            return original.call(state, expected) || (expected == BlockItemIds.MELON.block()
                && HubMaterialSurfaces.isSurfaceOf(state, Blocks.MELON));
        }
    }
}
