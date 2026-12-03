package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.preview.director.PreviewDirector;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ArcanaNet.class, remap = false)
abstract class PreviewFinisherDecisionTapMixin {
    @Inject(method = "finisherMotion", at = @At("HEAD"))
    private static void arcanaPreviewObserveDecision(LivingEntity caster, int duration, int variant, CallbackInfo ci) {
        PreviewDirector.observeFinisherDecision(caster.getUUID(), duration, variant);
    }
}
