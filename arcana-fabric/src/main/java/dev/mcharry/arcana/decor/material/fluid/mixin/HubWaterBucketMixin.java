package dev.mcharry.arcana.decor.material.fluid.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BucketItem.class)
abstract class HubWaterBucketMixin {
    @ModifyExpressionValue(method = "emptyContents", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;createLegacyBlock()Lnet/minecraft/world/level/block/state/BlockState;"),
            require = 1, allow = 1)
    private BlockState arcana$emptyThemedBucket(BlockState write, LivingEntity user, Level level, BlockPos pos) {
        // Native handling for evaporation, waterlogged blocks, sound, and drop/replace checks is unchanged.
        if (write.is(Blocks.WATER) && (HubMaterialFluids.isWaterBucket(this) || HubMaterialFluids.isWater(level.getBlockState(pos)))) {
            return HubMaterialFluids.carryWater(write);
        }
        return write;
    }
}
