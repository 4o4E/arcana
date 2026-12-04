package dev.mcharry.arcana.decor.material.tiles.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoubleBlockCombiner;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class HubChestMixins {
    private HubChestMixins() {}

    @Mixin(ChestBlock.class)
    static class Pairing {
        @WrapOperation(method = "chestCanConnectTo", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private boolean arcana$acceptSameWoodenFamily(BlockState candidate, Object expected, Operation<Boolean> original) {
            return original.call(candidate, expected) || (expected instanceof Block first
                    && HubMaterialBlockEntities.sameWoodenChestFamily(first, candidate.getBlock()));
        }
    }

    @Mixin(DoubleBlockCombiner.class)
    static class Combine {
        @WrapOperation(method = "combineWithNeigbour", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"))
        private static boolean arcana$acceptMixedHalves(BlockState candidate, Object expected, Operation<Boolean> original) {
            // The rest of DoubleBlockCombiner still requires correct facing, opposite halves and the exact BE type.
            // This one check serves the native menu, analog output, hopper access and renderer lid interpolation.
            return original.call(candidate, expected) || (expected instanceof Block first
                    && HubMaterialBlockEntities.sameWoodenChestFamily(first, candidate.getBlock()));
        }
    }
}
