package dev.mcharry.arcana.preview.director.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.mcharry.arcana.preview.director.RidingPreview;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AvatarRenderer.class, remap = false)
abstract class PreviewRiderRenderTapMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("RETURN"))
    private void arcanaPreviewObserveRider(Avatar rider, AvatarRenderState state, float partial, CallbackInfo ci) {
        RidingPreview.observeAvatar(rider, state, partial);
    }

    @Inject(method = "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("RETURN"), order = 1100)
    private void arcanaPreviewObserveRiderModel(AvatarRenderState state, PoseStack matrices, float bodyRot, float scale, CallbackInfo ci) {
        RidingPreview.observeRiderModel(state);
    }
}
