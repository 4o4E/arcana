package dev.mcharry.arcana.decor.material.circuit.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.ExperimentalRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.NeighborUpdater;
import net.minecraft.world.level.redstone.RedstoneWireEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** The only equivalence is the two wire instances, at the 26.3 wire protocol boundaries. */
final class HubCircuitWireMixins {
    private static final String IS_BLOCK = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubCircuitWireMixins() {}

    @Mixin(RedstoneWireBlock.class)
    static class Wire {
        @Unique
        private static final ThreadLocal<Boolean> arcana$measuringBlockPower = new ThreadLocal<>();

        @WrapOperation(method = "updateIndirectNeighbourShapes", at = @At(value = "INVOKE", target = IS_BLOCK),
            require = 3, allow = 3)
        private boolean arcana$mixedWireShapes(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }

        @WrapOperation(method = "checkCornerChangeAt", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$mixedWireCorners(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }

        // The only read of this argument is the native experimental evaluator's source==this guard.
        @ModifyVariable(method = "neighborChanged", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private Block arcana$mixedExperimentalSource(Block source) {
            var self = (RedstoneWireBlock) (Object) this;
            return HubMaterialCircuits.crossesWireIdentity(self, source) ? self : source;
        }

        // Vanilla mutes the evaluating wire instance while looking for non-wire signals. Mute its
        // paired counterpart only during that read, so a mixed dust line still attenuates and clears.
        @WrapOperation(method = "getBlockSignal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getBestNeighborSignal(Lnet/minecraft/core/BlockPos;)I"))
        private int arcana$measureNonDustPower(Level level, BlockPos pos, Operation<Integer> original) {
            if (!HubMaterialCircuits.isPairedWire(this) || arcana$measuringBlockPower.get() != null) {
                return original.call(level, pos);
            }
            arcana$measuringBlockPower.set(Boolean.TRUE);
            try {
                return original.call(level, pos);
            } finally {
                arcana$measuringBlockPower.remove();
            }
        }

        @WrapOperation(method = {"getDirectSignal", "getSignal", "isSignalSource"}, at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/level/block/RedstoneWireBlock;shouldSignal:Z"), require = 3, allow = 3)
        private boolean arcana$mutePairedDust(RedstoneWireBlock wire, Operation<Boolean> original) {
            return original.call(wire) && (!HubMaterialCircuits.isPairedWire(wire) || arcana$measuringBlockPower.get() == null);
        }
    }

    @Mixin(RedstoneWireEvaluator.class)
    static class Incoming {
        @WrapOperation(method = "getWireSignal", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$readMixedWirePower(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }
    }

    @Mixin(ExperimentalRedstoneWireEvaluator.class)
    static class Experimental {
        @WrapOperation(method = {"updatePowerStrength", "calculateCurrentChanges", "enqueueNeighborWire"},
            at = @At(value = "INVOKE", target = IS_BLOCK), require = 3, allow = 3)
        private boolean arcana$updateMixedWirePower(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }
    }

    @Mixin(NeighborUpdater.class)
    interface ShapeUpdates {
        @WrapOperation(method = "executeShapeUpdate", at = @At(value = "INVOKE", target = IS_BLOCK))
        private static boolean arcana$keepPairedExperimentalShapeGuard(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }
    }

    @Mixin(DiodeBlock.class)
    static class DiodeInput {
        @WrapOperation(method = "getInputSignal", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$readReplacementDust(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }
    }

    @Mixin(SignalGetter.class)
    interface ControlInput {
        @WrapOperation(method = "getControlInputSignal", at = @At(value = "INVOKE", target = IS_BLOCK, ordinal = 1))
        private boolean arcana$readReplacementControlDust(BlockState state, Object wire, Operation<Boolean> original) {
            return original.call(state, wire) || HubMaterialCircuits.crossesWireIdentity(state.getBlock(), wire);
        }
    }
}
