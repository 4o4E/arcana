package dev.mcharry.arcana.client.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.gear.QuidditchClient;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.entity.TrainingDummy;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class TrainingDummyRenderer extends MobRenderer<TrainingDummy, TrainingDummyRenderer.State, TrainingDummyRenderer.WoodModel> {
    private static final Identifier TEXTURE = Arcana.id("textures/entity/training_dummy.png");
    private final ItemModelResolver items;

    public static void init() {
        EntityRendererRegistry.register(TrainingDummy.TYPE, TrainingDummyRenderer::new);
        EntityRendererRegistry.register(ArcanaBroom.TYPE, BroomRenderer::new);
        QuidditchClient.init();
    }

    public TrainingDummyRenderer(EntityRendererProvider.Context context) {
        super(context, new WoodModel(WoodModel.layer().bakeRoot()), .35f);
        items = context.getItemModelResolver();
        addLayer(new ItemInHandLayer<>(this));
    }

    @Override
    public State createRenderState() { return new State(); }

    @Override
    public Identifier getTextureLocation(State state) { return TEXTURE; }

    @Override
    public void extractRenderState(TrainingDummy entity, State state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        ArmedEntityRenderState.extractArmedEntityRenderState(entity, state, items, partialTick);
        state.motion = ArcanaClient.actionProgress(entity.getId(), partialTick);
    }

    static final class State extends HumanoidRenderState {
        float motion;
    }

    static final class WoodModel extends HumanoidModel<State> {
        WoodModel(ModelPart root) { super(root); }

        static LayerDefinition layer() {
            MeshDefinition mesh = new MeshDefinition();
            var root = mesh.getRoot();
            root.addOrReplaceChild("head", CubeListBuilder.create().texOffs(0, 0).addBox(-4, -7, -3.5f, 8, 7, 7),
                    PartPose.offset(0, 1, 0)).addOrReplaceChild("hat", CubeListBuilder.create(), PartPose.ZERO);
            root.addOrReplaceChild("body", CubeListBuilder.create().texOffs(0, 16).addBox(-3.5f, 0, -2.5f, 7, 12, 5)
                    .texOffs(24, 16).addBox(-2.5f, 12, -2, 5, 9, 4)
                    .texOffs(28, 32).addBox(-4.5f, 21, -3.5f, 9, 3, 7), PartPose.ZERO);
            root.addOrReplaceChild("right_arm", CubeListBuilder.create().texOffs(0, 36).addBox(-2, -2, -1.5f, 4, 11, 3),
                    PartPose.offset(-5, 3, 0));
            root.addOrReplaceChild("left_arm", CubeListBuilder.create().texOffs(14, 36).addBox(-2, -2, -1, 4, 9, 2),
                    PartPose.offset(5, 3, 0));
            root.addOrReplaceChild("right_leg", CubeListBuilder.create().texOffs(0, 52).addBox(-4, -1, -2, 4, 2, 4),
                    PartPose.offset(-2, 23, 0));
            root.addOrReplaceChild("left_leg", CubeListBuilder.create().texOffs(16, 52).addBox(0, -1, -2, 4, 2, 4),
                    PartPose.offset(2, 23, 0));
            return LayerDefinition.create(mesh, 64, 64);
        }

        @Override
        public void setupAnim(State state) {
            super.setupAnim(state);
            var main = getArm(state.mainArm);
            var idle = getArm(state.mainArm.getOpposite());
            float side = main == rightArm ? -1 : 1;
            float windup = state.motion < 0 ? 0 : Mth.clamp(state.motion / .7f, 0, 1);
            float release = state.motion < 0 ? 0 : Mth.clamp((state.motion - .7f) / .3f, 0, 1);
            main.xRot = -.50f - .90f * windup - .36f * release;
            main.yRot = side * (.18f + .25f * Mth.sin(windup * Mth.PI));
            main.zRot = side * (.28f + .58f * windup - .69f * release);
            idle.xRot = -.08f - .20f * windup;
            idle.zRot = -side * .20f;
        }
    }
}
