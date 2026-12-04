package dev.mcharry.arcana.client.decor.material.barrier.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.BlockEntityWithBoundingBoxRenderer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class BarrierDebugMixins {
    private BarrierDebugMixins() {}

    @Mixin(ClientLevel.class)
    static abstract class Marker {
        // Keep the original creative/main-hand/BlockItem gates and its exact placed-block match.
        // The archived particle remains invisible even when this native marker is emitted.
        @WrapOperation(method = "getMarkerParticleTarget", at = @At(value = "INVOKE",
            target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"))
        private boolean arcana$allowHubBarrierItem(Set<?> markerItems, Object heldItem, Operation<Boolean> original) {
            return original.call(markerItems, heldItem) || HubMaterialBarrier.isVariantItem(heldItem);
        }
    }

    @Mixin(BlockEntityWithBoundingBoxRenderer.class)
    static abstract class BoundingBox {
        // A separate, vanilla permission-gated structure box diagnostic, not a terrain face or particle.
        @WrapOperation(method = "extract", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private static boolean arcana$classifyHubBarrier(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.BARRIER && HubMaterialBarrier.isVariant(state));
        }
    }
}
