package dev.mcharry.arcana.preview.capture.mixin;

import dev.mcharry.arcana.preview.capture.PreviewCapture;
import dev.mcharry.arcana.preview.capture.PreviewWindowSafety;
import dev.mcharry.arcana.preview.director.RidingPreview;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
abstract class PreviewMinecraftMixin {
    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render()V", shift = At.Shift.AFTER))
    private void arcanaPreview$afterGameRender(CallbackInfo ci) {
        Minecraft client = (Minecraft) (Object) this;
        PreviewWindowSafety.requireHidden(client.getWindow().handle());
        RidingPreview.afterRender();
        PreviewCapture.afterGameRender(client.gameRenderer.mainRenderTarget());
    }
}
