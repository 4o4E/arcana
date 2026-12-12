package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.entity.Patronus;
import dev.mcharry.arcana.entity.PatronusForm;
import java.util.EnumMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

public final class PatronusRenderer extends EntityRenderer<Patronus, PatronusRenderer.State> {
    private final Map<PatronusForm, PatronusModel> models = new EnumMap<>(PatronusForm.class);

    private PatronusRenderer(EntityRendererProvider.Context context) {
        super(context);
        for (PatronusForm form : PatronusForm.values()) models.put(form, new PatronusModel(form));
    }

    public static void init() {
        PatronusRadiance.init();
        EntityRendererRegistry.register(Patronus.TYPE, PatronusRenderer::new);
    }
    @Override public State createRenderState() { return new State(); }

    @Override
    public void extractRenderState(Patronus spirit, State state, float partialTick) {
        super.extractRenderState(spirit, state, partialTick);
        state.form = spirit.form();
        state.yaw = spirit.getYRot(partialTick);
        state.channeling = spirit.channeling();
        state.fade = Mth.clamp(Math.min(state.ageInTicks / 9, spirit.remaining() / 20f), .07f, 1f);
        state.scale = spirit.modelScale();
    }

    @Override
    protected AABB getBoundingBoxForCulling(Patronus spirit, float partialTick) {
        float scale = spirit.modelScale();
        return super.getBoundingBoxForCulling(spirit, partialTick).inflate(1.7 * scale, scale, 1.7 * scale);
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        float time = state.ageInTicks;
        float fade = state.fade;
        float channel = state.channeling ? 1 : 0;
        float scale = state.scale;
        float ignition = Math.max(0, 1 - time / 23);
        float breathing = .92f + .08f * Mth.sin(time * .21f);
        pose.pushPose();
        pose.translate(0, scale * .97, 0);
        pose.rotate(camera.orientation);
        collector.order(1).submitCustomGeometry(pose, PatronusRadiance.HALO, (transform, out) -> {
            PatronusRadiance.halo(transform, out, 0, 0, scale * 1.92f, scale * 1.52f,
                    PatronusRadiance.color(0x8acaff, fade * breathing * (99 + 56 * channel + 68 * ignition)));
            PatronusRadiance.halo(transform, out, 0, .07f, scale * .86f, scale * .72f,
                    PatronusRadiance.color(0xe8f8ff, fade * breathing * (77 + 43 * channel + 70 * ignition)));
        });
        pose.popPose();

        pose.pushPose();
        pose.translate(0, .09 + .08 * Mth.sin(time * .18f), 0);
        pose.rotateDegrees(Axis.YP, 180 - state.yaw);
        pose.scale(-scale, -scale, scale);
        PatronusModel model = models.get(state.form);
        collector.submitCustomGeometry(pose, RenderTypes.entityTranslucentEmissive(Arcana.id("textures/entity/patronus.png")),
                (transform, vertices) -> model.draw(transform, vertices, time, fade, channel));
        pose.popPose();
        super.submit(state, pose, collector, camera);
    }

    static final class State extends EntityRenderState {
        PatronusForm form;
        float yaw, fade, scale;
        boolean channeling;
    }
}
