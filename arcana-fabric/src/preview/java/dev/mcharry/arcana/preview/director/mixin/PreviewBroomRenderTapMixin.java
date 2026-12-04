package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.preview.director.RidingPreview;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.mcharry.arcana.client.entity.BroomRenderer", remap = false)
abstract class PreviewBroomRenderTapMixin {
    @Inject(method = "extractRenderState(Ldev/mcharry/arcana/entity/ArcanaBroom;Ldev/mcharry/arcana/client/entity/BroomRenderer$State;F)V",
            at = @At("RETURN"))
    private void arcanaPreviewObserveBroom(ArcanaBroom broom, @Coerce EntityRenderState state, float partial, CallbackInfo ci) {
        RidingPreview.observeBroom(broom, state, partial);
    }
}
