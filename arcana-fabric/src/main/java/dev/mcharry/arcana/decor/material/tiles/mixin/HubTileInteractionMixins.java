package dev.mcharry.arcana.decor.material.tiles.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.CatSitOnBlockGoal;
import net.minecraft.world.entity.ai.sensing.PiglinSpecificSensor;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.golem.CopperGolemAi;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class HubTileInteractionMixins {
    private static final String STATE_IS = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubTileInteractionMixins() {}

    @Mixin(AbstractContainerMenu.class)
    static class Menus {
        @WrapOperation(method = "lambda$stillValid$0", at = @At(value = "INVOKE", target = STATE_IS))
        private static boolean arcana$allowNativeMenu(BlockState state, Object expected, Operation<Boolean> original) {
            // Leave the rest of stillValid (including distance and interaction permissions) intact.
            return original.call(state, expected) || ((expected == Blocks.BEACON || expected == Blocks.ENCHANTING_TABLE)
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(Level.class)
    static class AnalogOutput {
        @WrapOperation(method = "updateNeighbourForOutputSignal", at = @At(value = "INVOKE", target = STATE_IS), require = 2)
        private boolean arcana$notifyVariantComparator(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.COMPARATOR
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(RedstoneWireBlock.class)
    static class WireSupport {
        @WrapOperation(method = "canSurviveOn", at = @At(value = "INVOKE", target = STATE_IS))
        private boolean arcana$nativeHopperSupportsWire(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.HOPPER
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(JukeboxPlayable.class)
    static class RecordInsertion {
        @WrapOperation(method = "tryInsertIntoJukebox", at = @At(value = "INVOKE", target = STATE_IS))
        private static boolean arcana$allowNativeJukebox(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlockEntities.matchesVanilla(state, expected);
        }
    }

    @Mixin(Allay.class)
    static class AllayDance {
        @WrapOperation(method = "shouldStopDancing", at = @At(value = "INVOKE", target = STATE_IS))
        private boolean arcana$keepDancingAtJukebox(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlockEntities.matchesVanilla(state, expected);
        }
    }

    @Mixin(Parrot.class)
    static class ParrotDance {
        @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = STATE_IS))
        private boolean arcana$keepDancingAtJukebox(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.JUKEBOX
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(CatSitOnBlockGoal.class)
    static class CatSeats {
        @WrapOperation(method = {"lambda$static$0", "lambda$static$2"},
                at = @At(value = "INVOKE", target = STATE_IS), require = 2)
        private static boolean arcana$allowSameNativeSeats(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlockEntities.matchesVanilla(state, expected);
        }
    }

    @Mixin(CopperGolemAi.class)
    static class GolemStorage {
        @WrapOperation(method = "lambda$static$1", at = @At(value = "INVOKE", target = STATE_IS), require = 2)
        private static boolean arcana$allowSameNativeChests(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || HubMaterialBlockEntities.matchesVanilla(state, expected);
        }
    }

    @Mixin(PiglinSpecificSensor.class)
    static class PiglinRepellent {
        @WrapOperation(method = "isValidRepellent", at = @At(value = "INVOKE", target = STATE_IS))
        private static boolean arcana$requireLitSoulCampfire(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.SOUL_CAMPFIRE
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(targets = "net.minecraft.world.level.block.entity.SpawnerBlockEntity$1")
    static class SpawnerEvents {
        @WrapOperation(method = "broadcastEvent", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/Level;blockEvent(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;II)V"))
        private void arcana$deliverEventToLiveVariant(Level level, BlockPos position, Block expected, int event,
                                                     int data, Operation<Void> original) {
            BlockState state = level.getBlockState(position);
            original.call(level, position, HubMaterialBlockEntities.matchesVanilla(state, expected) ? state.getBlock() : expected,
                    event, data);
        }
    }
}
