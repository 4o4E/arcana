package dev.mcharry.arcana.client.beast.sky;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.sky.Hippogriff;
import dev.mcharry.arcana.beast.sky.SkyBeasts;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class SkyBeastClient {
    private SkyBeastClient() {}
    public static void init() { EntityRendererRegistry.register(SkyBeasts.HIPPOGRIFF, Renderer::new); }

    static final class State extends LivingEntityRenderState { float bow; boolean flying, saddle; }
    static final class Renderer extends MobRenderer<Hippogriff, State, BeastModel> {
        private static final Identifier TEXTURE = Arcana.id("textures/entity/hippogriff.png");
        Renderer(EntityRendererProvider.Context context) { super(context, new BeastModel(), .72f); }
        @Override public State createRenderState() { return new State(); }
        @Override public Identifier getTextureLocation(State state) { return TEXTURE; }
        @Override public void extractRenderState(Hippogriff beast, State state, float partial) {
            super.extractRenderState(beast, state, partial);
            state.bow = beast.bowAmount(partial); state.saddle = beast.saddled(); state.flying = beast.flying();
        }
    }
    static final class BeastModel extends EntityModel<State> {
        private final ModelPart neck, tail, saddle;
        private final ModelPart[] legs = new ModelPart[4], wings = new ModelPart[2];
        BeastModel() {
            super(bake()); neck = root().getChild("neck"); tail = root().getChild("tail"); saddle = root().getChild("saddle");
            for (int i=0; i<4; i++) legs[i] = root().getChild("leg" + i);
            for (int i=0; i<2; i++) wings[i] = root().getChild("wing" + i);
        }
        @Override public void setupAnim(State s) {
            super.setupAnim(s);
            float time = s.ageInTicks;
            float walk = Math.min(1, s.walkAnimationSpeed), stride = s.walkAnimationPos * .65f;
            neck.xRot = s.bow * 1.06f + s.xRot * .007f + Mth.sin(time * .10f) * .025f;
            neck.yRot = Mth.clamp(s.yRot * Mth.DEG_TO_RAD, -.77f, .77f) * (1 - .7f * s.bow);
            tail.xRot = -.16f + (s.flying ? -.40f : .08f * walk * Mth.cos(stride));
            tail.zRot = .09f * Mth.sin(time * .14f);
            saddle.visible = s.saddle;
            for (int i=0;i<4;i++) {
                float diagonal = (i == 0 || i == 3) ? 1 : -1;
                legs[i].xRot = s.flying ? (i < 2 ? .79f : .65f) : diagonal * Mth.cos(stride) * walk * .82f;
            }
            for (int i=0;i<2;i++) {
                int side = i==0 ? -1 : 1;
                wings[i].yRot = -side * (s.flying ? .19f : 1.31f);
                wings[i].zRot = side * (s.flying ? -.12f + Mth.sin(time * .43f) * .66f : .19f + .025f * Mth.sin(time * .11f));
            }
        }
        private static CubeListBuilder material(int id) { return CubeListBuilder.create().texOffs((id%4)*64,(id/4)*64); }
        private static void box(PartDefinition parent, String name, int color, float x, float y, float z, float w, float h, float d) {
            parent.addOrReplaceChild(name, material(color).addBox(x,y,z,w,h,d), PartPose.ZERO);
        }
        private static ModelPart bake() {
            // Atlas cells: horsehide, pale feathers, slate, gold, hooves, primaries, saddle, eyes.
            MeshDefinition mesh = new MeshDefinition(); PartDefinition root = mesh.getRoot();
            box(root,"barrel",0,-5,2,-8,10,10,19); box(root,"rump",0,-5.3f,2.7f,5,10.6f,9.6f,9);
            box(root,"ruff",2,-5.4f,.4f,-10.4f,10.8f,10,9);
            PartDefinition neck = root.addOrReplaceChild("neck", material(1).addBox(-3.6f,-8,-4.2f,7.2f,10,7), PartPose.offset(0,3,-8));
            box(neck,"crown",1,-3.8f,-12,-7.2f,7.6f,6.1f,7.3f);
            box(neck,"bill",3,-2.6f,-9.4f,-11.4f,5.2f,2.7f,4.4f); box(neck,"hook",4,-1.8f,-8.65f,-12,3.6f,3.3f,1.4f);
            for (int side:new int[]{-1,1}) {
                box(neck,"iris"+side,3, side<0?-3.99f:3.76f,-10.65f,-6.3f,.25f,1.65f,1.8f);
                box(neck,"pupil"+side,7,side<0?-4.06f:3.98f,-10.55f,-6.1f,.1f,1.4f,.7f);
                neck.addOrReplaceChild("crest"+side,material(2).addBox(-.8f,-4,-.8f,1.6f,4.5f,2),PartPose.offsetAndRotation(side*2.65f,-11,-1.2f,-.55f,0,side*.13f));
                for(int j=0;j<3;j++) box(neck,"mantle"+side+j,1,side<0?-4.05f:2.55f,-5+j*1.3f,-3.4f+j*1.6f,1.5f,5,1.65f);
            }
            for (int i=0;i<4;i++) {
                int side=i%2==0?-1:1; boolean front=i<2;
                PartDefinition leg=root.addOrReplaceChild("leg"+i,material(front?2:0).addBox(-1.85f,0,-2,3.7f,7,4),PartPose.offset(side*3.6f,9,front?-6.4f:9.5f));
                box(leg,"shin",front?3:0,-1.15f,6,front?-1.15f:-.3f,2.3f,7.2f,2.4f);
                box(leg,"foot",front?3:4,-1.5f,12.3f,-1.6f,3,2.7f,3.3f);
                if(front) for(int j=-1;j<=1;j++) box(leg,"talon"+j,4,j*1.13f-.45f,13.6f,-3.7f+Math.abs(j)*.6f,.9f,1.1f,2.8f);
            }
            PartDefinition tail=root.addOrReplaceChild("tail",material(4).addBox(-1.5f,-.5f,-.5f,3,7,3),PartPose.offset(0,4,13));
            box(tail,"brush",0,-1.25f,5,1.2f,2.5f,8.5f,3);
            for(int i=0;i<2;i++) {
                int side=i==0?-1:1;
                PartDefinition wing=root.addOrReplaceChild("wing"+i,material(2).addBox(side<0?-9:0,-1.2f,-2,9,2.4f,8),PartPose.offset(side*4.5f,2,-6));
                for(int j=0;j<5;j++) {
                    float length=13-j*1.55f, start=5.2f-j*.65f;
                    wing.addOrReplaceChild("primary"+j, material(j%2==0?5:2).addBox(side<0?-length:0,-.5f,0,length,1.05f,2.45f),
                        PartPose.offsetAndRotation(side*start,.36f+j*.06f,-2.3f+j*1.55f,0,-side*(.20f+j*.095f),0));
                }
                box(wing,"coverts",1,side<0?-7.5f:.5f,-1.48f,-1.4f,7,1,2.7f);
            }
            PartDefinition saddle=root.addOrReplaceChild("saddle",material(6).addBox(-4.4f,-.75f,-3,8.8f,1.6f,7.5f),PartPose.offset(0,1.7f,1));
            for(int side:new int[]{-1,1}) box(saddle,"girth"+side,6,side<0?-5.45f:4.8f,.5f,-.25f,.65f,9,1.55f);
            return LayerDefinition.create(mesh,256,128).bakeRoot();
        }
    }
}
