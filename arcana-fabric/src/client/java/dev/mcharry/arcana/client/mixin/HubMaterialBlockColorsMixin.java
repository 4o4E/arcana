package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.decor.material.HubMaterialBlockColors;
import net.minecraft.client.color.block.BlockColors;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockColors.class)
abstract class HubMaterialBlockColorsMixin {
    @Inject(method = "createDefault", at = @At("RETURN"))
    private static void arcana$addNativeMaterialTints(CallbackInfoReturnable<BlockColors> callback) {
        HubMaterialBlockColors.register(callback.getReturnValue());
    }
}
