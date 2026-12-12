package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.mcharry.arcana.entity.PatronusWave;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

public final class PatronusWaveRenderer extends EntityRenderer<PatronusWave, PatronusWaveRenderer.State> {
    private PatronusWaveRenderer(EntityRendererProvider.Context context) { super(context); }

    public static void init() { EntityRendererRegistry.register(PatronusWave.TYPE, PatronusWaveRenderer::new); }
    @Override public State createRenderState() { return new State(); }

    @Override
    public void extractRenderState(PatronusWave wave, State state, float partialTick) {
        super.extractRenderState(wave, state, partialTick);
        state.yaw = wave.getYRot();
        state.radius = wave.radius();
        state.fan = wave.fan();
        state.opening = wave.opening();
        state.progress = Mth.clamp(state.ageInTicks / wave.duration(), .015f, 1);
    }

    @Override
    protected AABB getBoundingBoxForCulling(PatronusWave wave, float partialTick) {
        return wave.getBoundingBox().inflate(wave.radius(), 2, wave.radius());
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        float progress = state.progress;
        boolean opening = state.opening;
        if (opening && progress < .56f) {
            pose.pushPose();
            pose.translate(0, 1.05, 0);
            pose.rotate(camera.orientation);
            float release = 1 - progress / .56f;
            collector.submitCustomGeometry(pose, PatronusRadiance.HALO, (transform, out) -> {
                PatronusRadiance.halo(transform, out, 0, 0, 2.25f + progress, 1.9f + progress,
                        PatronusRadiance.color(0x88cfff, 166 * release * release));
                PatronusRadiance.halo(transform, out, 0, 0, .79f + progress, .76f + progress,
                        PatronusRadiance.color(0xf4fbff, 232 * release * release));
            });
            pose.popPose();
        }

        pose.pushPose();
        pose.rotateDegrees(Axis.YP, -state.yaw);
        float travel = progress * (.70f + .30f * progress);
        float radius = Math.max(.21f, state.radius * travel);
        float fade = (1 - progress) * (1 - progress);
        float width = .84f + .095f * radius;
        boolean fan = state.fan;
        collector.submitCustomGeometry(pose, PatronusRadiance.CREST, (transform, out) -> {
            float alpha = fade * (opening ? 227 : 151);
            band(transform, out, radius, Math.min(radius * .62f, width), progress, fan, alpha, .13f, .05f, 0x92ccff);
            band(transform, out, radius, Math.min(radius * .44f, width * .52f), progress, fan, alpha * .94f, .48f,
                    1.51f * (1 - progress), 0xe5f7ff);
            if (radius > 1.3f) band(transform, out, radius * .76f, Math.min(radius * .20f, width * .54f), progress + .16f,
                    fan, alpha * .56f, .33f, .72f * (1 - progress), 0x76bafb);
        });
        pose.popPose();
    }

    private static void band(PoseStack.Pose pose, VertexConsumer output, float radius, float width, float progress,
                             boolean fan, float alpha, float lift, float height, int rgb) {
        int segments = fan ? 44 : 74;
        for (int i = 0; i < segments; i++) {
            float before = i / (float) segments;
            float after = (i + 1) / (float) segments;
            edge(pose, output, before, 0, radius - width, progress, fan, alpha, lift, height, rgb);
            edge(pose, output, after, 0, radius - width, progress, fan, alpha, lift, height, rgb);
            edge(pose, output, after, 1, radius + width, progress, fan, alpha, lift, height, rgb);
            edge(pose, output, before, 1, radius + width, progress, fan, alpha, lift, height, rgb);
        }
    }

    private static void edge(PoseStack.Pose pose, VertexConsumer output, float along, float edge, float radius,
                             float progress, boolean fan, float alpha, float lift, float height, int rgb) {
        float angle = fan ? (along - .5f) * Mth.PI : along * Mth.TWO_PI;
        float crest = .66f + .34f * Mth.sin(angle * 5f - progress * 13);
        float taper = fan ? Mth.clamp(Math.min(along, 1 - along) * 13, 0, 1) : 1;
        float y = lift + (1 - edge) * height * crest;
        PatronusRadiance.vertex(pose, output, Mth.sin(angle) * radius, y, Mth.cos(angle) * radius,
                along, edge, PatronusRadiance.color(rgb, alpha * taper));
    }

    static final class State extends EntityRenderState {
        float yaw, radius, progress;
        boolean fan, opening;
    }
}
