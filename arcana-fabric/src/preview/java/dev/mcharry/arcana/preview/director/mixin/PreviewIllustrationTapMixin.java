package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.client.book.SpellIllustrations;
import dev.mcharry.arcana.preview.director.PreviewDirector;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SpellIllustrations.class, remap = false)
abstract class PreviewIllustrationTapMixin {
    @Inject(method = "texture", at = @At("RETURN"))
    private static void arcanaPreviewObserveTexture(GuiGraphicsExtractor graphics, Identifier icon, int x, int y,
                                                    int width, int height, int artWidth, int artHeight, int tint,
                                                    CallbackInfo ci) {
        PreviewDirector.observeIllustration(icon, width, height);
    }
}
