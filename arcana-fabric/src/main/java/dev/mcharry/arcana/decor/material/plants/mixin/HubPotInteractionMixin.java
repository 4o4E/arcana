package dev.mcharry.arcana.decor.material.plants.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPots;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FlowerPotBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FlowerPotBlock.class)
abstract class HubPotInteractionMixin {
    @ModifyExpressionValue(method = "useItemOn", at = @At(value = "INVOKE",
        target = "Ljava/util/Map;getOrDefault(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), require = 1, allow = 1)
    private Object arcana$fillThemedPot(Object result, ItemStack stack) {
        return HubMaterialPots.filledPot((FlowerPotBlock) (Object) this, ((BlockItem) stack.getItem()).getBlock(), (Block) result);
    }

    @ModifyExpressionValue(method = "useWithoutItem", at = @At(value = "FIELD",
        target = "Lnet/minecraft/world/level/block/Blocks;FLOWER_POT:Lnet/minecraft/world/level/block/Block;"), require = 1, allow = 1)
    private Block arcana$emptyThemedPot(Block result) {
        return HubMaterialPots.emptyPot((FlowerPotBlock) (Object) this, result);
    }
}
