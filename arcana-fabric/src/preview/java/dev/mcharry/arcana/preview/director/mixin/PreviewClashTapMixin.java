package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.mcharry.arcana.client.ClashPrompt", remap = false)
abstract class PreviewClashTapMixin {
    @Inject(method = "update", at = @At("RETURN"))
    private void arcanaPreviewObservePrompt(long match, int round, int key, int remaining, float progress,
                                              boolean active, float now, CallbackInfo ci) {
        PreviewDirector.observePrompt(match, round, key, remaining, progress, active);
    }
}
