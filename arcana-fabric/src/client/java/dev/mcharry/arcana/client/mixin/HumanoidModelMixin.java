package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.AvatarMotionState;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HumanoidModel.class)
abstract class HumanoidModelMixin {
    @Shadow @Final public ModelPart body;
    @Shadow @Final public ModelPart head;
    @Shadow public abstract ModelPart getArm(HumanoidArm arm);

    // Player sleeves are children of these arm parts, held items use translateToHand on them,
    // and the separate armor models run this same pose with the same AvatarRenderState.
    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V", at = @At("RETURN"))
    private void arcana$poseWandArm(HumanoidRenderState state, CallbackInfo callback) {
        if (!(state instanceof AvatarRenderState avatar) || avatar.isSpectator || avatar.isVisuallySwimming) return;
        var sample = ((AvatarMotionState) avatar).arcana$thirdPose();
        if (sample == null) return;
        if (state.mainArm == HumanoidArm.LEFT) sample = sample.mirrored();
        var pose = sample.wand();
        var arm = getArm(state.mainArm);
        float weight = sample.wandBlend();
        if (weight == 0) {
            // Preserve the previous third-person pose for the non-basic spells.
            arm.xRot += arcana$radians(pose.pitch());
            arm.yRot += arcana$radians(pose.yaw());
            arm.zRot += arcana$radians(pose.roll());
            arm.x -= pose.lateral() * 2;
            arm.y -= pose.rise() * 3;
            arm.z -= pose.forward() * 3;
            return;
        }
        if (state.isFallFlying) return;

        var supportArm = getArm(state.mainArm == HumanoidArm.RIGHT ? HumanoidArm.LEFT : HumanoidArm.RIGHT);
        var support = sample.support();
        if (!state.isUsingItem || state.useItemHand != InteractionHand.OFF_HAND) {
            supportArm.xRot += arcana$radians(support.pitch());
            supportArm.yRot += arcana$radians(support.yaw());
            supportArm.zRot += arcana$radians(support.roll());
        }
        arm.xRot = arcana$blendAngle(arm.xRot, pose.pitch(), weight);
        arm.yRot = arcana$blendAngle(arm.yRot, pose.yaw(), weight);
        arm.zRot = arcana$blendAngle(arm.zRot, pose.roll(), weight);

        var torso = sample.torso();
        var inverseBefore = new Quaternionf().rotationZYX(body.zRot, body.yRot, body.xRot).invert();
        body.xRot += arcana$radians(torso.pitch());
        body.yRot += arcana$radians(torso.yaw());
        body.zRot += arcana$radians(torso.roll());
        var delta = new Quaternionf().rotationZYX(body.zRot, body.yRot, body.xRot).mul(inverseBefore);

        // Humanoid shoulders and neck are sibling parts. Carry their pivots with the exact torso
        // rotation around the waist instead of sliding an arm off its shoulder to fake a longer reach.
        var waistOffset = inverseBefore.conjugate().transform(new Vector3f(0, 10, 0));
        float x = body.x + waistOffset.x, y = body.y + waistOffset.y, z = body.z + waistOffset.z;
        var scratch = new Vector3f();
        arcana$rotatePivot(body, delta, x, y, z, scratch);
        arcana$rotatePivot(head, delta, x, y, z, scratch); // keep the view/aim direction unchanged
        arcana$attachArm(arm, delta, x, y, z, scratch);
        arcana$attachArm(supportArm, delta, x, y, z, scratch);
    }

    @Unique
    private static void arcana$rotatePivot(ModelPart part, Quaternionf delta, float x, float y, float z, Vector3f scratch) {
        delta.transform(scratch.set(part.x - x, part.y - y, part.z - z));
        part.x = x + scratch.x;
        part.y = y + scratch.y;
        part.z = z + scratch.z;
    }

    @Unique
    private static void arcana$attachArm(ModelPart arm, Quaternionf delta, float x, float y, float z, Vector3f scratch) {
        arcana$rotatePivot(arm, delta, x, y, z, scratch);
        var local = new Quaternionf().rotationZYX(arm.zRot, arm.yRot, arm.xRot).premul(delta);
        local.getEulerAnglesZYX(scratch);
        arm.xRot = scratch.x;
        arm.yRot = scratch.y;
        arm.zRot = scratch.z;
    }

    @Unique
    private static float arcana$blendAngle(float fromRadians, float toDegrees, float weight) {
        return fromRadians + (float) Math.IEEEremainder(arcana$radians(toDegrees) - fromRadians, 2 * Math.PI) * weight;
    }

    @Unique
    private static float arcana$radians(float degrees) { return (float) Math.toRadians(degrees); }
}
