package dev.mcharry.arcana.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import dev.mcharry.arcana.client.AvatarMotionState;
import dev.mcharry.arcana.client.FirstPersonWandGrip;
import dev.mcharry.arcana.client.SpellMotionCatalog;
import dev.mcharry.arcana.item.ArcanaItems;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class FirstPersonWandMixin {
    @Unique private static final boolean ARCANA_TRACE_GRIP = Boolean.getBoolean("arcana.firstperson.gripTrace");
    @Unique private long arcana$lastGripTrace;
    @Unique private boolean arcana$lastGripCast;
    @Unique private Identifier arcana$lastGripModel;
    @Unique private HumanoidArm arcana$lastGripArm;

    @Invoker("renderPlayerHand")
    abstract void arcana$submitPlayerHand(PoseStack matrices, SubmitNodeCollector collector, int light,
                                         HumanoidArm arm, PlayerRenderState player);

    @Inject(method = "submitArmWithItem", at = @At("HEAD"), cancellable = true)
    private void arcana$poseWandHand(PlayerRenderState player, FirstPersonHandsAndItemsRenderState hands,
                                     float partial, float pitch, InteractionHand hand, float swing, ItemStack item,
                                     float equip, PoseStack matrices, SubmitNodeCollector collector, int light,
                                     CallbackInfo callback) {
        if (hand != InteractionHand.MAIN_HAND || hands.isScoping || !ArcanaItems.isWand(item)) return;
        var avatar = player.avatarRenderState;
        if (avatar == null || hands.mainHandRenderState.isEmpty()) return;
        Identifier model = item.get(DataComponents.ITEM_MODEL);
        if (model == null) return;
        var grip = FirstPersonWandGrip.forModel(model.getNamespace(), model.getPath());
        if (grip == null) return;
        var pose = ((AvatarMotionState) avatar).arcana$pose();
        HumanoidArm arm = avatar.mainArm;
        var rig = FirstPersonWandGrip.bind(arm == HumanoidArm.LEFT, avatar.skin.model() == PlayerModelType.SLIM,
                equip, swing, pose, grip);

        // Vanilla has already applied the hand-view transforms. Keep this replacement strictly inside
        // its main-hand branch and cancel so the independently anchored stock item is never submitted.
        boolean armVisible = !avatar.isInvisible;
        boolean trace = ARCANA_TRACE_GRIP && arcana$shouldTrace(model, arm, pose != null);
        Vector3f armGrip = null;
        matrices.pushPose();
        try {
            matrices.mulPose(rig.arm());
            if (trace) armGrip = rig.armGrip(matrices.last().pose());
            if (armVisible) arcana$submitPlayerHand(matrices, collector, light, arm, player);
        } finally {
            matrices.popPose();
        }
        matrices.pushPose();
        try {
            matrices.mulPose(rig.item());
            hands.mainHandRenderState.submit(matrices, collector, light, OverlayTexture.NO_OVERLAY, 0);
            if (trace) arcana$traceGrip(model, arm, equip, swing, armVisible, pose, armGrip, rig, matrices);
        } finally {
            matrices.popPose();
        }
        callback.cancel();
    }

    @Unique
    private boolean arcana$shouldTrace(Identifier model, HumanoidArm arm, boolean casting) {
        long now = System.nanoTime();
        if (casting == arcana$lastGripCast && arm == arcana$lastGripArm && model.equals(arcana$lastGripModel)
                && now - arcana$lastGripTrace < 100_000_000L) return false;
        arcana$lastGripTrace = now;
        arcana$lastGripCast = casting;
        arcana$lastGripArm = arm;
        arcana$lastGripModel = model;
        return true;
    }

    @Unique
    private static void arcana$traceGrip(Identifier model, HumanoidArm arm, float equip, float swing, boolean armVisible,
                                         SpellMotionCatalog.Pose pose, Vector3f palm, FirstPersonWandGrip.Rig rig,
                                         PoseStack matrices) {
        var itemSubmission = matrices.last().pose();
        var socket = rig.wandGrip(itemSubmission);
        var axis = rig.bakedItem(itemSubmission).transformDirection(0, 1, 0, new Vector3f()).normalize();
        LogUtils.getLogger().info("ARCANA_FP_GRIP model={} hand={} phase={} armSubmitted={} itemSubmitted=true equip={} "
                        + "swing={} pitch={} yaw={} roll={} anchorError={} socket=({},{},{}) axis=({},{},{})",
                model, arm == HumanoidArm.LEFT ? "left" : "right", pose == null ? "idle" : "cast", armVisible, equip,
                swing, pose == null ? 0 : pose.pitch(), pose == null ? 0 : pose.yaw(), pose == null ? 0 : pose.roll(),
                palm.distance(socket), socket.x, socket.y, socket.z, axis.x, axis.y, axis.z);
    }
}
