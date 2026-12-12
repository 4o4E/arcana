package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.mcharry.arcana.entity.PatronusShield;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

public final class PatronusShieldRenderer extends EntityRenderer<PatronusShield, PatronusShieldRenderer.State> {
    private static final int SLICES = 64;
    private static final int RINGS = 18;

    private PatronusShieldRenderer(EntityRendererProvider.Context context) { super(context); }

    public static void init() { EntityRendererRegistry.register(PatronusShield.TYPE, PatronusShieldRenderer::new); }
    @Override public State createRenderState() { return new State(); }

    @Override
    public void extractRenderState(PatronusShield shield, State state, float partialTick) {
        super.extractRenderState(shield, state, partialTick);
        state.radius = shield.radius(state.ageInTicks);
        state.phoenix = shield.phoenix();
    }

    @Override
    protected AABB getBoundingBoxForCulling(PatronusShield shield, float partialTick) {
        float radius = shield.radius(shield.tickCount + partialTick) + .6f;
        return shield.getBoundingBox().inflate(radius, 0, radius).expandTowards(0, radius, 0);
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        float age = state.ageInTicks;
        float radius = state.radius;
        float fade = Mth.clamp(Math.min((age + 2) / 4, (PatronusShield.PULSE_TICKS - age) / 9), 0, 1);
        int blue = state.phoenix ? 0xc5dfff : 0x8dcfff;
        int crest = state.phoenix ? 0xffeedc : 0xe3f6ff;
        if (age < 12) {
            pose.pushPose();
            pose.translate(0, .35, 0);
            pose.rotate(camera.orientation);
            collector.submitCustomGeometry(pose, PatronusRadiance.HALO, (transform, out) ->
                    PatronusRadiance.halo(transform, out, 0, 0, 2.2f, 1.67f,
                            PatronusRadiance.color(crest, 173 * fade * (1 - age / 12))));
            pose.popPose();
        }
        collector.submitCustomGeometry(pose, PatronusRadiance.SHELL, (transform, out) -> surface(transform, out, radius, age, fade, blue));
        collector.submitCustomGeometry(pose, PatronusRadiance.CREST, (transform, out) -> {
            groundRim(transform, out, radius, PatronusRadiance.color(crest, 236 * fade));
            ribbon(transform, out, radius, .23f + .57f * (age / PatronusShield.PULSE_TICKS), .030f, 147 * fade, crest);
        });
    }

    private static void surface(PoseStack.Pose pose, VertexConsumer out, float radius, float age, float fade, int color) {
        for (int ring = 0; ring < RINGS; ring++) for (int i = 0; i < SLICES; i++) {
            float a = i / (float) SLICES, b = (i + 1) / (float) SLICES;
            float outer = (ring + 1) / (float) RINGS, inner = ring / (float) RINGS;
            shellPoint(pose, out, radius, a, inner, age, fade, color);
            shellPoint(pose, out, radius, b, inner, age, fade, color);
            shellPoint(pose, out, radius, b, outer, age, fade, color);
            shellPoint(pose, out, radius, a, outer, age, fade, color);
        }
    }

    private static void shellPoint(PoseStack.Pose pose, VertexConsumer out, float radius, float azimuth, float polar,
                                   float age, float fade, int color) {
        float ripple = .5f + .5f * Mth.sin(polar * 24 - age * .43f + Mth.sin(azimuth * Mth.TWO_PI * 5) * 1.4f);
        float rim = polar * polar * polar;
        point(pose, out, radius, azimuth, polar, polar, PatronusRadiance.color(color, fade * (20 + 93 * rim + 30 * ripple)));
    }

    private static void ribbon(PoseStack.Pose pose, VertexConsumer out, float radius, float center,
                               float width, float alpha, int rgb) {
        int color = PatronusRadiance.color(rgb, alpha);
        for (int i = 0; i < SLICES; i++) {
            float a = i / (float) SLICES, b = (i + 1) / (float) SLICES;
            float inner = center - width, outer = Math.min(1, center + width);
            point(pose, out, radius, a, inner, 0, color);
            point(pose, out, radius, b, inner, 0, color);
            point(pose, out, radius, b, outer, 1, color);
            point(pose, out, radius, a, outer, 1, color);
        }
    }

    private static void point(PoseStack.Pose pose, VertexConsumer out, float radius, float azimuth, float polar, float v, int color) {
        float around = azimuth * Mth.TWO_PI;
        float fromPole = polar * Mth.HALF_PI;
        float cross = radius * Mth.sin(fromPole);
        float height = polar == 1 ? 0 : radius * Mth.cos(fromPole);
        PatronusRadiance.vertex(pose, out, cross * Mth.cos(around), height, cross * Mth.sin(around), azimuth, v, color);
    }

    private static void groundRim(PoseStack.Pose pose, VertexConsumer out, float radius, int color) {
        float width = Math.clamp(radius * .057f, .16f, .72f);
        for (int i = 0; i < SLICES; i++) {
            float a = i / (float) SLICES, b = (i + 1) / (float) SLICES;
            point(pose, out, radius - width, a, 1, 0, color);
            point(pose, out, radius - width, b, 1, 0, color);
            point(pose, out, radius + width, b, 1, 1, color);
            point(pose, out, radius + width, a, 1, 1, color);
        }
    }

    static final class State extends EntityRenderState {
        float radius;
        boolean phoenix;
    }
}
