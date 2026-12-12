package dev.mcharry.arcana.client.beast.bird;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.bird.FieldBird;
import dev.mcharry.arcana.beast.bird.FieldBirds.Kind;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class FieldBirdClient {
    private FieldBirdClient() {}
    public static void init() {
        for (Kind kind : Kind.values()) EntityRendererRegistry.register(kind.type, ctx -> new Renderer(ctx, kind));
    }
    private static final class State extends LivingEntityRenderState { int posture, morph; }
    private static final class Renderer extends MobRenderer<FieldBird, State, BirdModel> {
        final Identifier[] textures;
        Renderer(EntityRendererProvider.Context ctx, Kind k) {
            super(ctx, new BirdModel(k), k == Kind.SNIDGET ? .12f : .26f);
            textures = new Identifier[k == Kind.FWOOPER ? 4 : 1];
            for (int i = 0; i < textures.length; i++) textures[i] = Arcana.id("textures/entity/field_birds/" + k.id + (textures.length == 1 ? "" : "_" + i) + ".png");
        }
        @Override public State createRenderState() { return new State(); }
        @Override public Identifier getTextureLocation(State s) { return textures[s.morph]; }
        @Override public void extractRenderState(FieldBird e, State s, float delta) {
            super.extractRenderState(e, s, delta); s.posture = e.posture(); s.morph = Math.floorMod(e.getUUID().hashCode(), textures.length);
        }
    }
    private static final class BirdModel extends EntityModel<State> {
        final Kind kind;
        final ModelPart head, left, right, tail, legL, legR;
        BirdModel(Kind k) {
            super(mesh(k)); kind = k; head = root().getChild("head"); tail = root().getChild("tail");
            left = root().getChild("wingL"); right = root().getChild("wingR");
            legL = root().getChild("legL"); legR = root().getChild("legR");
        }
        // Units are model pixels, with y=24 at the feet. The four species differ in skeletal proportions,
        // wing shape, bill, tail, crown and feet, not just plumage colour.
        static ModelPart mesh(Kind k) {
            MeshDefinition m = new MeshDefinition(); PartDefinition root = m.getRoot();
            boolean d = k == Kind.DIRICAWL, a = k == Kind.AUGUREY, g = k == Kind.SNIDGET;
            float w = d ? 10 : a ? 4 : g ? 3.4f : 5.6f, h = d ? 8 : a ? 6 : g ? 3 : 5.7f;
            float len = d ? 13 : a ? 8 : g ? 4 : 7, foot = d ? 3 : a ? 5 : g ? .8f : 3;
            float y = 24 - foot - h/2, hy = y - h/2 - (a ? 4 : d ? 0 : .4f), hz = -len*.31f;
            float skull = d ? 5.7f : a ? 3.5f : g ? 2.5f : 4.7f;
            root.addOrReplaceChild("breast", CubeListBuilder.create().texOffs(0,0)
                    .addBox(-w/2, -h/2, -len/2, w,h,len)
                    .texOffs(0,32).addBox(-w*.41f, -.22f*h, -len*.54f, w*.82f,h*.65f, len*.4f), PartPose.offset(0,y,0));
            if (a) root.addOrReplaceChild("neck", CubeListBuilder.create().texOffs(16,32).addBox(-1.3f,-5,-1.4f,2.6f,6,2.8f), PartPose.offset(0,y-2,hz));
            CubeListBuilder face = CubeListBuilder.create().texOffs(0,15).addBox(-skull/2,-skull*.75f,-skull*.5f,skull,skull,skull)
                    .texOffs(0,64).addBox(-skull*.24f,-skull*.27f,-skull*.5f-(a?4.4f:d?3.7f:g?1.3f:2),skull*.48f,skull*.33f,a?4.5f:d?3.8f:g?1.4f:2.1f);
            if (d || !a && !g) face.texOffs(0,64).addBox(-skull*.19f,-skull*.02f,-skull*.5f-(d?3.6f:1.9f),skull*.38f,skull*.23f,1);
            for(int s : new int[]{-1,1}) {
                float eye = skull*.21f;
                face.texOffs(64,64).addBox(s*skull/2-.16f,-skull*.52f,-skull*.33f,.32f,eye,eye);
                face.texOffs(96,64).addBox(s*skull/2-.18f,-skull*.51f,-skull*.33f,.36f,eye*.32f,eye*.32f);
            }
            PartDefinition hd = root.addOrReplaceChild("head", face, PartPose.offset(0,hy,hz));
            if (!g) for(int s:new int[]{-1,1}) hd.addOrReplaceChild("crest"+s,CubeListBuilder.create().texOffs(64,32)
                    .addBox(-.5f,-(d?2:a?3:3.8f),-.4f,1,d?2:a?3:3.8f,1),PartPose.offsetAndRotation(s*skull*.22f,-skull*.72f,skull*.2f,-.45f,0,s*.18f));
            float wing = g ? 3.8f : d ? 2.8f : a ? 5.6f : 4.4f;
            for(int s:new int[]{-1,1}) {
                root.addOrReplaceChild(s<0?"wingL":"wingR", CubeListBuilder.create().texOffs(64,0)
                        .addBox(s<0?-1.1f:0,-.2f,-len*.33f,1.1f,wing,len*.74f)
                        .texOffs(64,32).addBox(s<0?-1.22f:.12f,wing*.56f,-len*.10f,1.1f,wing*.42f,len*.65f),
                        PartPose.offsetAndRotation(s*w*.48f,y-h*.28f,0,.14f,0,0));
                root.addOrReplaceChild(s<0?"legL":"legR", CubeListBuilder.create().texOffs(0,64)
                        .addBox(-.45f,0,-.45f,.9f,foot,.9f)
                        .addBox(d?-1.2f:-.65f,foot-.55f,d?-2.2f:-1.15f,d?2.4f:1.3f,.55f,d?3.2f:1.8f), PartPose.offset(s*w*.25f,24-foot,0));
            }
            float tl = a ? 9 : d ? 3.3f : g ? 1.7f : 5.4f;
            root.addOrReplaceChild("tail", CubeListBuilder.create().texOffs(64,32)
                    .addBox(-w*.34f,-.65f,-.5f,w*.68f,1.3f,tl)
                    .texOffs(64,0).addBox(-w*.16f,-.8f,tl*.48f,w*.32f,1.1f,tl*.72f),
                    PartPose.offsetAndRotation(0,y-h*.13f,len*.44f,d?.6f:a?-.24f:.13f,0,0));
            return LayerDefinition.create(m,128,96).bakeRoot();
        }
        @Override public void setupAnim(State s) {
            super.setupAnim(s);
            float t=s.ageInTicks, flap;
            head.yRot = s.yRot * Mth.DEG_TO_RAD * .78f; head.xRot = s.xRot * Mth.DEG_TO_RAD * .7f;
            if(kind==Kind.SNIDGET) flap = .94f + Mth.sin(t*(s.posture==FieldBird.DART?2.65f:1.8f))*.77f;
            else if(s.posture==FieldBird.ALERT) flap=.8f+Mth.sin(t*.9f)*.25f;
            else if(s.posture==FieldBird.SONG) { flap=.21f+Mth.sin(t*.37f)*.13f; head.xRot-=.25f+Mth.sin(t*.55f)*.18f; }
            else if(s.posture==FieldBird.FORECAST) { flap=.24f; head.xRot-=.55f; }
            else if(s.posture==FieldBird.SHELTER) { flap=.02f; head.xRot+=.45f; head.y+=1.2f; }
            else flap=.055f+.03f*Mth.sin(t*.12f);
            left.zRot=flap; right.zRot=-flap;
            tail.xRot+=.065f*Mth.sin(t*.17f); legL.xRot+=Mth.sin(s.walkAnimationPos*.9f)*s.walkAnimationSpeed;
            legR.xRot-=Mth.sin(s.walkAnimationPos*.9f)*s.walkAnimationSpeed;
        }
    }
}
