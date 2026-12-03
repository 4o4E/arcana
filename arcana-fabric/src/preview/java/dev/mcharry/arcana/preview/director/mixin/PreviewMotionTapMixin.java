package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.mcharry.arcana.client.ClientMotion", remap = false)
abstract class PreviewMotionTapMixin {
    @Inject(method = "receive", at = @At("TAIL"))
    private static void arcanaPreviewObserveMotion(int entity, String spell, int duration, int combo, int tick,
                                                     float partial, CallbackInfo ci) {
        PreviewDirector.observeMotion(entity, spell, duration, combo);
    }

    @Inject(method = "receiveFinisher(IIIIF)V", at = @At("TAIL"))
    private static void arcanaPreviewObserveFinisher(int entity, int duration, int variant, int tick,
                                                       float partial, CallbackInfo ci) {
        PreviewDirector.observeFinisherMotion(entity, duration, variant);
    }
}
