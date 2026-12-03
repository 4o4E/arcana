package dev.mcharry.arcana.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.client.AvatarMotionState;
import dev.mcharry.arcana.item.ArcanaItems;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class FirstPersonWandMixin {
    @Invoker("renderPlayerArm")
    abstract void arcana$submitPlayerArm(PoseStack matrices, SubmitNodeCollector collector, int light, float equip,
                                        float swing, HumanoidArm arm, PlayerRenderState player);

    @Inject(method = "submitArmWithItem", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", ordinal = 0, shift = At.Shift.AFTER))
    private void arcana$poseWandHand(PlayerRenderState player, FirstPersonHandsAndItemsRenderState hands,
                                     float partial, float pitch, InteractionHand hand, float swing, ItemStack item,
                                     float equip, PoseStack matrices, SubmitNodeCollector collector, int light,
                                     CallbackInfo callback) {
        if (hand != InteractionHand.MAIN_HAND || !ArcanaItems.isWand(item)) return;
        var avatar = player.avatarRenderState;
        var pose = ((AvatarMotionState) avatar).arcana$pose();
        if (pose == null) return;
        float mirror = avatar.mainArm == HumanoidArm.RIGHT ? 1 : -1;
        // Pivot near the grip; rotating around the camera would send the wand out of view.
        matrices.translate(pose.lateral() * mirror * .72f, pose.rise() * .80f, -pose.forward() * .63f);
        matrices.translate(mirror * .52f, -.50f, -.64f);
        matrices.rotateDegrees(Axis.YP, pose.yaw() * mirror * .50f);
        matrices.rotateDegrees(Axis.XP, pose.pitch() * .34f);
        matrices.rotateDegrees(Axis.ZP, pose.roll() * mirror * .61f);
        matrices.translate(-mirror * .52f, .50f, .64f);
        if (!avatar.isInvisible) {
            matrices.pushPose();
            arcana$submitPlayerArm(matrices, collector, light, equip, 0, avatar.mainArm, player);
            matrices.popPose();
        }
    }
}
