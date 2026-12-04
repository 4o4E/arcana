package dev.mcharry.arcana.decor.material.utility.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import net.minecraft.world.damagesource.FallLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Extend the specific 26.3 singleton checks that are not already handled by a native class or tag. */
final class HubUtilityMixins {
    private static final String IS_BLOCK = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubUtilityMixins() {}

    @Mixin(AnvilBlock.class)
    static abstract class AnvilWear {
        // Both AnvilMenu and FallingBlockEntity use this. Keep the native facing and transition to vanilla damaged anvil.
        @WrapOperation(method = "damage", at = @At(value = "INVOKE", target = IS_BLOCK, ordinal = 1))
        private static boolean arcana$wearChippedAnvil(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected)
                || (expected == Blocks.CHIPPED_ANVIL && HubMaterialUtilities.isChippedAnvil(state));
        }
    }

    @Mixin(LadderBlock.class)
    static abstract class LadderPlacement {
        @WrapOperation(method = "getStateForPlacement", at = @At(value = "INVOKE", target = IS_BLOCK), allow = 1)
        private boolean arcana$guardMixedPlacement(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialUtilities.isMixedLadderPair(state, expected);
        }
    }

    @Mixin(LivingEntity.class)
    static abstract class TrapdoorClimbing {
        @WrapOperation(method = "trapdoorUsableAsLadder", at = @At(value = "INVOKE", target = IS_BLOCK), allow = 1)
        private boolean arcana$climbThroughOpenTrapdoor(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialUtilities.isMixedLadderPair(state, expected);
        }
    }

    @Mixin(FallLocation.class)
    static abstract class LadderFallLocation {
        @WrapOperation(method = "blockToFallLocation", at = @At(value = "INVOKE", target = IS_BLOCK, ordinal = 0))
        private static boolean arcana$reportLadderFall(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialUtilities.isMixedLadderPair(state, expected);
        }
    }
}
