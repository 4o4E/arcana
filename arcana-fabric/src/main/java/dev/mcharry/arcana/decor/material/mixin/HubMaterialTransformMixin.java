package dev.mcharry.arcana.decor.material.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockTransformer.class)
abstract class HubMaterialTransformMixin {
    @WrapOperation(method = "transformBlock", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/feature/stateproviders/BlockStateProvider;getOptionalState(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState arcana$extendNativeToolProducts(BlockStateProvider provider, LevelAccessor level, RandomSource random,
        BlockPos pos, Operation<BlockState> original, @Local(argsOnly = true) UseOnContext use,
        @Local BlockTransformer.BlockTransformData rule) {
        BlockState result = original.call(provider, level, random, pos);
        if (result != null) return result;
        var transformer = use.getItemInHand().get(DataComponents.BLOCK_TRANSFORMER);
        if (transformer == null) return null;
        // Keep the vanilla operation's face restriction, sound, damage, advancement and game event.
        // The tag-driven shovel and regular farmland rules do not need identity adaptations.
        if (transformer.is(BlockTransformers.AXE) && rule.sound().value() == SoundEvents.AXE_STRIP.value()) {
            return HubMaterialBlocks.strippedLog(level.getBlockState(pos));
        }
        if (transformer.is(BlockTransformers.HOE) && rule.sound().value() == SoundEvents.HOE_TILL.value()
            && rule.loot().isEmpty() && level.getBlockState(pos.above()).is(BlockTags.AIR)) {
            return HubMaterialBlocks.tilledCoarseDirt(level.getBlockState(pos));
        }
        return null;
    }
}
