package dev.mcharry.arcana.preview.capture.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = InputConstants.class, remap = false)
abstract class PreviewInputConstantsMixin {
    @Inject(method = {"grabMouse(Lcom/mojang/blaze3d/platform/Window;DD)V",
            "releaseMouse(Lcom/mojang/blaze3d/platform/Window;DD)V"}, at = @At("HEAD"), cancellable = true)
    private static void arcanaPreview$leaveDesktopPointerAlone(CallbackInfo ci) {
        ci.cancel();
    }
}
