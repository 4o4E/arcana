package dev.mcharry.arcana.decor.material.plants.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPlants;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.TallFlowerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class HubPlantMixins {
    private HubPlantMixins() {}

    @Mixin(DoublePlantBlock.class)
    abstract static class Pairing {
        private static final String STATE_IS = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

        // Keep native direction/half checks; relax only the matching partner identity.
        @WrapOperation(method = "updateShape", at = @At(value = "INVOKE", target = STATE_IS), allow = 1)
        private boolean arcana$pairOnNeighborUpdate(BlockState neighbor, Object expected, Operation<Boolean> original) {
            return original.call(neighbor, expected) || HubMaterialPlants.isMixedTallPair(neighbor, expected);
        }

        @WrapOperation(method = "canSurvive", at = @At(value = "INVOKE", target = STATE_IS), allow = 1)
        private boolean arcana$pairOnSurvivalCheck(BlockState neighbor, Object expected, Operation<Boolean> original) {
            return original.call(neighbor, expected) || HubMaterialPlants.isMixedTallPair(neighbor, expected);
        }

        @WrapOperation(method = "preventDropFromBottomPart", at = @At(value = "INVOKE", target = STATE_IS), allow = 1)
        private static boolean arcana$pairOnCreativeBreak(BlockState neighbor, Object expected, Operation<Boolean> original) {
            return original.call(neighbor, expected) || HubMaterialPlants.isMixedTallPair(neighbor, expected);
        }
    }

    @Mixin(TallFlowerBlock.class)
    abstract static class Bonemeal {
        @WrapOperation(method = "performBonemeal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/TallFlowerBlock;popResource(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;)V"), allow = 1)
        private void arcana$duplicateMixedPairFromRoot(Level level, BlockPos pos, ItemStack product,
                Operation<Void> original, @Local(argsOnly = true) BlockState state) {
            // An unchanged vanilla rose top can sit above an Arcana root. Clicking either half
            // duplicates the rooted plant identity; normal native spawning still runs once.
            if (state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER) {
                BlockState root = level.getBlockState(pos.below());
                if (HubMaterialPlants.isMixedTallPair(root, state.getBlock())
                    && root.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
                    product = new ItemStack(root.getBlock());
                }
            }
            original.call(level, pos, product);
        }
    }

    @Mixin(DataComponentInitializers.class)
    abstract static class ItemComponents {
        @ModifyExpressionValue(method = "build", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/component/DataComponentInitializers;runInitializers(Lnet/minecraft/core/HolderLookup$Provider;)Ljava/util/Map;"))
        private Map<ResourceKey<?>, DataComponentMap.Builder> arcana$copyNativePlantComponents(
                Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
            if ((Object) this == BuiltInRegistries.DATA_COMPONENT_INITIALIZERS) HubMaterialPlants.copyNativeItemComponents(pending);
            return pending;
        }
    }
}
