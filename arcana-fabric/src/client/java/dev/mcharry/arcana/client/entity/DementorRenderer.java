package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.entity.Dementor;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class DementorRenderer extends EntityRenderer<Dementor, DementorRenderer.State> {
    private static final Identifier TEXTURE = Arcana.id("textures/entity/dementor.png");
    private final Robes robes = new Robes();

    private DementorRenderer(EntityRendererProvider.Context context) { super(context); }

    public static void init() { EntityRendererRegistry.register(Dementor.TYPE, DementorRenderer::new); }
    @Override public State createRenderState() { return new State(); }

    @Override
    public void extractRenderState(Dementor dementor, State state, float partialTick) {
        super.extractRenderState(dementor, state, partialTick);
        state.yaw = dementor.getYRot(partialTick);
        state.visible = !dementor.isInvisible();
        state.dying = dementor.deathTime > 0;
        state.repelFlash = Mth.clamp(1 - dementor.flashAge(partialTick) / Dementor.FLASH_TICKS, 0, 1);
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        if (state.visible) {
            pose.pushPose();
            pose.translate(0, .045 * Mth.sin(state.ageInTicks * .17f), 0);
            pose.rotateDegrees(Axis.YP, 180 - state.yaw);
            pose.scale(-1, -1, 1);
            collector.submitModel(robes, state, pose, RenderTypes.entityTranslucent(TEXTURE), state.lightCoords,
                    OverlayTexture.NO_OVERLAY, state.dying ? 0x65c0c4cf : 0xffcfd7e6, null, state.outlineColor);
            pose.popPose();
            if (state.repelFlash > 0) {
                float flash = state.repelFlash;
                pose.pushPose();
                pose.translate(0, 1.24, 0);
                pose.rotate(camera.orientation);
                collector.order(1).submitCustomGeometry(pose, PatronusRadiance.HALO, (transform, out) -> {
                    float strength = flash * flash;
                    PatronusRadiance.halo(transform, out, 0, 0, 1.29f + (1 - flash) * .6f, 1.86f,
                            PatronusRadiance.color(0x8acfff, 176 * strength));
                    PatronusRadiance.halo(transform, out, 0, .15f, .62f, .86f,
                            PatronusRadiance.color(0xf4fbff, 238 * strength));
                });
                pose.popPose();
            }
        }
        super.submit(state, pose, collector, camera);
    }

    static final class State extends EntityRenderState {
        float yaw, repelFlash;
        boolean visible, dying;
    }

    private static final class Robes extends Model<State> {
        private final ModelPart left, right, hood;
        private final ModelPart[] tatters = new ModelPart[7];

        Robes() {
            super(bake(), RenderTypes::entityTranslucent);
            left = root().getChild("left_arm");
            right = root().getChild("right_arm");
            hood = root().getChild("hood");
            for (int i = 0; i < tatters.length; i++) tatters[i] = root().getChild("tatter" + i);
        }

        @Override
        public void setupAnim(State state) {
            super.setupAnim(state);
            float time = state.ageInTicks;
            left.xRot += Mth.sin(time * .15f) * .17f;
            right.xRot += Mth.cos(time * .15f) * .17f;
            hood.zRot += Mth.sin(time * .11f) * .09f;
            for (int i = 0; i < tatters.length; i++) {
                tatters[i].xRot += Mth.sin(time * .19f + i) * .18f;
                tatters[i].zRot += Mth.sin(time * .13f - i) * .08f;
            }
        }

        private static ModelPart bake() {
            MeshDefinition mesh = new MeshDefinition();
            PartDefinition root = mesh.getRoot();
            root.addOrReplaceChild("mantle", CubeListBuilder.create().texOffs(0, 0)
                    .addBox(-6.7f, 0, -4.5f, 13.4f, 5, 9)
                    .addBox(-5.2f, 4, -3.9f, 10.4f, 17, 7.8f)
                    .addBox(-6.1f, 16, -4.5f, 12.2f, 9, 9), PartPose.offset(0, -33.5f, 0));
            root.addOrReplaceChild("hood", CubeListBuilder.create().texOffs(48, 0)
                    .addBox(-4.8f, -9, -3.7f, 9.6f, 2.5f, 8.5f)
                    .addBox(-5.2f, -7, -4.7f, 2.1f, 9.5f, 8.8f)
                    .addBox(3.1f, -7, -4.7f, 2.1f, 9.5f, 8.8f)
                    .addBox(-3.3f, -6.8f, .25f, 6.6f, 9.6f, 4.8f)
                    .texOffs(100, 1).addBox(-3.15f, -6.65f, -2.9f, 6.3f, 8.95f, 1.4f),
                    PartPose.offsetAndRotation(0, -34.2f, -1.25f, .09f, 0, 0));
            for (int side : new int[]{-1, 1}) {
                root.addOrReplaceChild(side == -1 ? "left_arm" : "right_arm", CubeListBuilder.create().texOffs(0, 42)
                        .addBox(-2.5f, 0, -2.6f, 5, 17, 5.2f)
                        .addBox(-3, 10.5f, -2.9f, 6, 6.5f, 5.8f)
                        .texOffs(68, 43).addBox(-1.55f, 15.4f, -1.2f, 3.1f, 3.1f, 2.4f)
                        .addBox(-1.55f, 17.4f, -1.2f, .66f, 3.8f, .8f)
                        .addBox(-.36f, 17.4f, -1.2f, .66f, 4.5f, .8f)
                        .addBox(.83f, 17.4f, -1.2f, .66f, 3.3f, .8f),
                        PartPose.offsetAndRotation(side * 6.1f, -32, 0, -.69f, side * .18f, -side * .38f));
            }
            for (int i = 0; i < 7; i++) {
                double angle = i * Math.PI * 2 / 7;
                float length = 10 + (i * 7 % 8);
                root.addOrReplaceChild("tatter" + i, CubeListBuilder.create().texOffs(33, 59)
                        .addBox(-2.3f, 0, -.42f, 4.6f, length * .68f, .84f)
                        .texOffs(47, 70).addBox(-1.55f, length * .62f, -.34f, 3.1f, length * .38f, .68f)
                        .texOffs(60, 75).addBox(-.7f, length * .92f, -.24f, 1.4f, 2.6f, .48f),
                        PartPose.offsetAndRotation((float)Math.sin(angle) * 5, -12 - i % 3, (float)Math.cos(angle) * 3.6f,
                                .18f, (float) angle, .09f * (i - 3)));
            }
            return LayerDefinition.create(mesh, 128, 128).bakeRoot();
        }
    }
}
