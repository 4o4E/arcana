package dev.mcharry.arcana.decor.material.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.SpreadingSnowyBlock;
import net.minecraft.world.level.block.TallGrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

final class HubMaterialGrassMixins {
    private HubMaterialGrassMixins() {}

    @Mixin(SpreadingSnowyBlock.class)
    abstract static class Spread {
        @WrapOperation(method = "randomTick", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/level/block/SpreadingSnowyBlock;baseBlock:Lnet/minecraft/resources/ResourceKey;"))
        private ResourceKey<Block> arcana$chooseDecaySoil(SpreadingSnowyBlock grass, Operation<ResourceKey<Block>> original) {
            return HubMaterialBlocks.grassDecayBase(grass, original.call(grass));
        }

        @WrapOperation(method = "randomTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private boolean arcana$spreadOnEitherDirt(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlocks.matchesGrassSpreadBase(state, expected);
        }

        @WrapOperation(method = "randomTick", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/server/level/ServerLevel;setBlockAndUpdate(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
        private boolean arcana$preserveDestinationFamily(ServerLevel level, BlockPos pos, BlockState state, Operation<Boolean> original) {
            return original.call(level, pos, HubMaterialBlocks.grassSpreadOutput(state, level.getBlockState(pos)));
        }
    }

    @Mixin(GrassBlock.class)
    abstract static class Bonemeal {
        @WrapOperation(method = "placeBonemealEffect", at = @At(value = "FIELD",
            target = "Lnet/minecraft/data/worldgen/placement/VegetationPlacements;GRASS_BONEMEAL:Lnet/minecraft/resources/ResourceKey;"))
        private static ResourceKey<PlacedFeature> arcana$chooseBonemealOffspring(Operation<ResourceKey<PlacedFeature>> original,
            @Local(argsOnly = true) ServerLevel level, @Local(argsOnly = true) BlockPos pos) {
            return HubMaterialBlocks.grassBonemealFeature(level.getBlockState(pos.below()), original.call());
        }

        @WrapOperation(method = "stopBonemealSpread", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private boolean arcana$mixedGrassBonemeal(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlocks.matchesGrassBonemealSoil(state, expected);
        }

        @WrapOperation(method = "placeBonemealEffect", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private static boolean arcana$recognizeRestoredShortGrass(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlocks.matchesGrassBonemealPlant(state, expected);
        }
    }

    @Mixin(TallGrassBlock.class)
    abstract static class TallPlant {
        @Inject(method = "getGrownBlock", at = @At("HEAD"), cancellable = true)
        private static void arcana$preserveTallPlantFamily(BlockState original, CallbackInfoReturnable<DoublePlantBlock> cir) {
            var variant = HubMaterialBlocks.tallPlantProduct(original);
            if (variant != null) cir.setReturnValue(variant);
        }
    }
}
