package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import dev.mcharry.arcana.visual.SpellVisuals;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SpellVisuals.class, remap = false)
abstract class PreviewBasicCancelTapMixin {
    @Inject(method = "basicCancel", at = @At("RETURN"))
    private static void arcanaPreviewObserveBasicCancel(ServerLevel level, Vec3 point, Vec3 direction, CallbackInfo ci) {
        PreviewDirector.observeBasicCancel(level, point, direction);
    }
}
