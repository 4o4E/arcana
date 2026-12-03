package dev.mcharry.arcana.preview.capture.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.mcharry.arcana.preview.capture.PreviewWindowSafety;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Window.class, remap = false)
abstract class PreviewWindowMixin {
    @Shadow @Final private long handle;
    @Shadow private boolean fullscreenRequested;

    @Inject(method = "<init>(Lcom/mojang/blaze3d/platform/WindowEventHandler;Lcom/mojang/blaze3d/platform/DisplayData;"
            + "Ljava/lang/String;ZLjava/lang/String;Lcom/mojang/blaze3d/platform/MonitorManager;"
            + "Lcom/mojang/renderpearl/api/device/GpuBackend;I)V", at = @At("RETURN"))
    private void arcanaPreview$verifyGameWindow(CallbackInfo ci) {
        PreviewWindowSafety.requireHidden(handle);
        System.out.println("ARCANA_PREVIEW_WINDOW_HIDDEN");
    }

    @Inject(method = "setMode()V", at = @At("HEAD"))
    private void arcanaPreview$remainWindowed(CallbackInfo ci) {
        fullscreenRequested = false;
    }

    @Inject(method = {"restoreWindow()V", "updateWindowMouseGrab()V",
            "selectCursor(Lcom/mojang/blaze3d/platform/cursor/CursorType;)V"}, at = @At("HEAD"), cancellable = true)
    private void arcanaPreview$skipNativeWindowInteraction(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "isFocused()Z", at = @At("HEAD"), cancellable = true)
    private void arcanaPreview$simulateGameFocus(CallbackInfoReturnable<Boolean> cir) {
        // Java-side render, input logic and pause checks only; SDL focus never changes.
        cir.setReturnValue(true);
    }

    @Inject(method = "isIconified()Z", at = @At("HEAD"), cancellable = true)
    private void arcanaPreview$keepSurfaceRenderable(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
