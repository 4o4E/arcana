package dev.mcharry.arcana.client.gear;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.gear.Quidditch;
import dev.mcharry.arcana.gear.QuidditchBall;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;

public final class QuidditchClient {
    private QuidditchClient() {}

    public static void init() {
        EntityRendererRegistry.register(Quidditch.BALL, BallRenderer::new);
    }

    private static final class BallRenderer extends EntityRenderer<QuidditchBall, State> {
        private final ItemModelResolver items;

        BallRenderer(EntityRendererProvider.Context context) {
            super(context);
            items = context.getItemModelResolver();
        }

        @Override
        public State createRenderState() { return new State(); }

        @Override
        public void extractRenderState(QuidditchBall ball, State state, float partialTick) {
            super.extractRenderState(ball, state, partialTick);
            items.updateForNonLiving(state.item, ball.stack(), ItemDisplayContext.NONE, ball);
            state.height = ball.getBbHeight() * .5f;
            state.yaw = ((ball.tickCount + partialTick) * (ball.isSnitch() ? 19 : 7)) % 360;
        }

        @Override
        public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
            pose.pushPose();
            pose.translate(0, state.height, 0);
            pose.rotateDegrees(Axis.YP, state.yaw);
            state.item.submit(pose, collector, state.lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);
            pose.popPose();
            super.submit(state, pose, collector, camera);
        }
    }

    private static final class State extends EntityRenderState {
        final ItemStackRenderState item = new ItemStackRenderState();
        float height, yaw;
    }
}
