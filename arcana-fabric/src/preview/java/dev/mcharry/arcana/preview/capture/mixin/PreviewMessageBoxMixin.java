package dev.mcharry.arcana.preview.capture.mixin;

import com.mojang.blaze3d.platform.MessageBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MessageBox.class, remap = false)
abstract class PreviewMessageBoxMixin {
    @Inject(method = "error(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private static void arcanaPreview$logErrorInsteadOfOpeningDialog(String message, CallbackInfo ci) {
        System.err.println("Arcana preview: " + message);
        ci.cancel();
    }

    @Inject(method = "errorWithContinue(Ljava/lang/String;)Z", at = @At("HEAD"), cancellable = true)
    private static void arcanaPreview$declineDialog(String message, CallbackInfoReturnable<Boolean> cir) {
        System.err.println("Arcana preview: " + message);
        cir.setReturnValue(false);
    }
}
