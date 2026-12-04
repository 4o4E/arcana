package dev.mcharry.arcana.decor.material.barrier.mixin;

import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Block.class)
abstract class BarrierConnectionMixin {
    @Inject(method = "isExceptionForConnection", at = @At("HEAD"), cancellable = true)
    private static void arcana$excludeHubBarrierFromConnections(BlockState state, CallbackInfoReturnable<Boolean> result) {
        if (HubMaterialBarrier.isVariant(state)) result.setReturnValue(true);
    }
}
