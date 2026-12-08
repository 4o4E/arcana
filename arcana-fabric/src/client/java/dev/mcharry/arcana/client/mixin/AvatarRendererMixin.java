package dev.mcharry.arcana.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.AvatarMotionState;
import dev.mcharry.arcana.effect.Petrification;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.item.ArcanaItems;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
abstract class AvatarRendererMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("RETURN"))
    private void arcana$extractPose(Avatar avatar, AvatarRenderState state, float partialTick, CallbackInfo callback) {
        var motion = (AvatarMotionState) state;
        boolean holdingWand = Petrification.progress(avatar) == 0 && ArcanaItems.isWand(avatar.getMainHandItem());
        motion.arcana$setPose(holdingWand ? ArcanaClient.motion(avatar.getId(), partialTick) : null);
        motion.arcana$setThirdPose(holdingWand ? ArcanaClient.motionThird(avatar.getId(), partialTick) : null);
        // The vanilla bent thighs contact the narrow shaft about .55 blocks above the actual feet.
        // Store a model-space offset: setupRotations runs after the render stack's entity scale.
        motion.arcana$setBroomRenderY(avatar.getVehicle() instanceof ArcanaBroom broom
                ? (float) (Math.max(-.60, broom.shaftTopRelativeToRiderFeet() - .55 * state.scale) / state.scale) : 0);
    }

    @Inject(method = "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("RETURN"))
    private void arcana$rotateAvatar(AvatarRenderState state, PoseStack matrices, float bodyRot, float scale, CallbackInfo callback) {
        if (state.isSpectator || state.isVisuallySwimming || state.isFallFlying || state.deathTime > 0) return;
        var motion = (AvatarMotionState) state;
        if (motion.arcana$broomRenderY() != 0) matrices.translate(0, motion.arcana$broomRenderY(), 0);
        var pose = motion.arcana$thirdPose();
        if (pose == null || pose.rootYaw() == 0 || pose.rootYaw() == 360) return;
        // This pose stack wraps the full rendered model and its layers, not the camera or entity yaw.
        matrices.rotateDegrees(Axis.YP, state.mainArm == HumanoidArm.LEFT ? -pose.rootYaw() : pose.rootYaw());
    }
}
