package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.entity.ArcanaBroom;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;

final class BroomRenderer extends EntityRenderer<ArcanaBroom, BroomRenderer.State> {
    private final ItemModelResolver items;

    BroomRenderer(EntityRendererProvider.Context context) {
        super(context);
        items = context.getItemModelResolver();
    }

    @Override
    public State createRenderState() { return new State(); }

    @Override
    public void extractRenderState(ArcanaBroom broom, State state, float partialTick) {
        super.extractRenderState(broom, state, partialTick);
        items.updateForNonLiving(state.item, broom.stack(), ItemDisplayContext.NONE, broom);
        state.yaw = broom.getYRot(partialTick);
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        pose.pushPose();
        pose.translate(0, .09, 0);
        pose.rotateDegrees(Axis.YP, -state.yaw);
        state.item.submit(pose, collector, state.lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);
        pose.popPose();
        super.submit(state, pose, collector, camera);
    }

    static final class State extends EntityRenderState {
        final ItemStackRenderState item = new ItemStackRenderState();
        float yaw;
    }
}
