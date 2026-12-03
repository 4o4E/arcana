package dev.mcharry.arcana.preview.capture.mixin;

import com.mojang.renderpearl.backend.opengl.GlBackend;
import dev.mcharry.arcana.preview.capture.PreviewWindowSafety;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = GlBackend.class, remap = false)
abstract class PreviewGlBackendMixin {
    // This native call serves BOTH GlDevice's probe windows and the real Window.
    @Redirect(method = "createWindow(Ljava/lang/String;IIJ)J", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/sdl/SDLVideo;SDL_CreateWindow(Ljava/lang/CharSequence;IIJ)J"))
    private long arcanaPreview$createHiddenWindow(CharSequence title, int width, int height, long flags) {
        return PreviewWindowSafety.createHiddenGlWindow(title, width, height, flags);
    }
}
