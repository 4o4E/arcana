package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.preview.director.PreviewDirector;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class PreviewCameraMixin {
    @Shadow public abstract boolean isDetached();
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void arcanaPreviewFrameStage(float partial, CallbackInfo ci) {
        if (!isDetached()) return;
        var shot = PreviewDirector.cameraShot(partial);
        if (shot == null) return;
        setPosition(shot.position());
        setRotation(shot.yaw(), shot.pitch());
    }
}
