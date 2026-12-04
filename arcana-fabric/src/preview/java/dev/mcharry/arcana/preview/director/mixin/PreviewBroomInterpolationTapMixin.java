package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.preview.director.RidingPreview;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Entity.class, remap = false)
abstract class PreviewBroomInterpolationTapMixin {
    @Inject(method = "onInterpolationStart", at = @At("RETURN"))
    private void arcanaPreviewObserveInterpolation(InterpolationHandler handler, CallbackInfo ci) {
        if ((Object) this instanceof ArcanaBroom broom) RidingPreview.observeInterpolation(broom, handler);
    }
}
