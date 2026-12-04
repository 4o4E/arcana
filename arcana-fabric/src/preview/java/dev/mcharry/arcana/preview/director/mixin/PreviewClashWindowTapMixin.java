package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Measure actual completed server windows on the clock passed to production settlement. */
@Mixin(targets = "dev.mcharry.arcana.combat.ClashRounds", remap = false)
abstract class PreviewClashWindowTapMixin {
    @Shadow private int index;
    @Shadow private long openedAt;
    @Shadow private boolean finished;
    @Unique private int arcanaPreview$oldIndex;
    @Unique private long arcanaPreview$oldOpenedAt;

    @Inject(method = "advance(J)Z", at = @At("HEAD"))
    private void arcanaPreviewRememberWindow(long now, CallbackInfoReturnable<Boolean> callback) {
        arcanaPreview$oldIndex = index;
        arcanaPreview$oldOpenedAt = openedAt;
    }

    @Inject(method = "advance(J)Z", at = @At("RETURN"))
    private void arcanaPreviewObserveWindow(long now, CallbackInfoReturnable<Boolean> callback) {
        if (callback.getReturnValueZ()) {
            PreviewDirector.observeClashWindow(this, arcanaPreview$oldIndex, index, finished,
                    arcanaPreview$oldIndex < 0 ? 0 : now - arcanaPreview$oldOpenedAt);
        }
    }
}
