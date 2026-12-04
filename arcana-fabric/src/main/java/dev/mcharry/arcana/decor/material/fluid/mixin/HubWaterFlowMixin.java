package dev.mcharry.arcana.decor.material.fluid.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FlowingFluid.class)
abstract class HubWaterFlowMixin {
    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;createLegacyBlock()Lnet/minecraft/world/level/block/state/BlockState;"),
            require = 1, allow = 1)
    private BlockState arcana$retainCarrier(BlockState write, ServerLevel level, BlockPos pos, BlockState previous) {
        // Native drainage still writes air; native renewal may write a level-zero source.
        return HubMaterialFluids.isWater(previous) ? HubMaterialFluids.carryWater(write) : write;
    }

    @ModifyExpressionValue(method = "spreadTo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;createLegacyBlock()Lnet/minecraft/world/level/block/state/BlockState;"),
            require = 1, allow = 1)
    private BlockState arcana$inheritCarrier(BlockState write, LevelAccessor level, BlockPos pos,
            BlockState previous, Direction flowDirection) {
        // This call site is reached only on the native free-fluid branch, not LiquidBlockContainer placement.
        return HubMaterialFluids.inheritCarrier(write, level, pos, previous, flowDirection);
    }
}
