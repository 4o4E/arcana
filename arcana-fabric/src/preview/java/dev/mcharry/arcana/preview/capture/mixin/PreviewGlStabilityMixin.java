package dev.mcharry.arcana.preview.capture.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice", remap = false)
abstract class PreviewGlStabilityMixin {
    @Shadow protected static boolean USE_GL_ARB_draw_indirect;
    @Shadow protected static boolean USE_GL_ARB_multi_draw_indirect;

    @Inject(method = "<clinit>", at = @At("RETURN"))
    private static void arcanaPreview$useDirectDraws(CallbackInfo callback) {
        // Avoid the native indirect chunk draw crash on the hidden Windows OpenGL surface.
        USE_GL_ARB_draw_indirect = false;
        USE_GL_ARB_multi_draw_indirect = false;
        System.out.println("ARCANA_PREVIEW_OPENGL_DIRECT_DRAW");
    }
}
