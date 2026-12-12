package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.effect.PossessionView;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState.HandRenderSelection;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Substitute the tracked player's hand only in the extracted frame, leaving both inventories alone. */
@Mixin(LevelExtractor.class)
abstract class PossessionHandsMixin {
    @Inject(method = "extractPlayerState", at = @At("RETURN"))
    private void arcana$possessedHands(Camera camera, DeltaTracker delta, float partial, PlayerRenderState frame, CallbackInfo ci) {
        if (!frame.hasPlayer || !PossessionView.aimingAt(camera.entity())) return;
        var hands = frame.firstPersonHandsAndItems;
        hands.handRenderSelection = null;
        if (!(camera.entity() instanceof AbstractClientPlayer body)) return;
        var client = Minecraft.getInstance();
        if (!(client.getEntityRenderDispatcher().extractEntity(body, partial) instanceof AvatarRenderState avatar)) return;
        frame.avatarRenderState = avatar;
        hands.handRenderSelection = HandRenderSelection.RENDER_MAIN_HAND_ONLY;
        hands.attackHand = InteractionHand.MAIN_HAND;
        hands.viewXRot = hands.xBob = PossessionView.pitch();
        hands.viewYRot = hands.yBob = PossessionView.yaw();
        hands.mainHandItem = body.getMainHandItem();
        hands.mainHandHeight = hands.oldMainHandHeight = 1;
        hands.useItemRemainingTicks = body.getUseItemRemainingTicks();
        hands.mainHandUseDuration = hands.mainHandItem.getUseDuration(body);
        hands.mainHandChargeDuration = CrossbowItem.getChargeDuration(hands.mainHandItem, body);
        hands.hasMainHandMapData = false;
        hands.mainHandRenderState.clear();
        var context = avatar.mainArm == HumanoidArm.RIGHT
                ? ItemDisplayContext.FIRST_PERSON_RIGHT_HAND : ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
        client.getItemModelResolver().updateForLiving(hands.mainHandRenderState, hands.mainHandItem, context, body);
    }
}
