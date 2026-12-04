package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe values only after the production countdown and keycap rectangles have been submitted. */
@Mixin(targets = "dev.mcharry.arcana.client.ArcanaHud", remap = false)
abstract class PreviewClashHudTapMixin {
    @Inject(method = "drawClash(Ldev/mcharry/arcana/client/ArcanaHud$Fill;IIIFF)V", at = @At("RETURN"))
    private static void arcanaPreviewObserveHud(@Coerce Object fill, int x, int y, int key, float remaining,
                                                 float flash, CallbackInfo callback) {
        PreviewDirector.observeClashHud(key, remaining, flash);
    }
}
