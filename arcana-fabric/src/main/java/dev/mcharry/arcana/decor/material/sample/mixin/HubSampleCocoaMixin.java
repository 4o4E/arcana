package dev.mcharry.arcana.decor.material.sample.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.sample.HubMaterialSamples;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CocoaBlock.class)
abstract class HubSampleCocoaMixin {
    @WrapOperation(method = "canSurvive", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/world/level/block/state/BlockState;is(Lnet/minecraft/tags/TagKey;)Z"))
    private boolean arcana$attachToPhysicalJungleWood(BlockState support, TagKey<Block> tag, Operation<Boolean> original) {
        return original.call(support, tag) || HubMaterialSamples.supportsCocoaOnPhysicalWood(this, support);
    }
}
