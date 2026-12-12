package dev.mcharry.arcana.client.beast.lake;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.lake.*;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class LakeBeastClient {
    private LakeBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(LakeBeasts.RAMORA,c -> new Renderer<>(c,false));
        EntityRendererRegistry.register(LakeBeasts.KELPIE,c -> new Renderer<>(c,true));
    }
    private static final class State extends LivingEntityRenderState { boolean swimming; }
    private static final class Renderer<T extends LakeAnimal> extends MobRenderer<T,State,Body> {
        private final Identifier texture;
        Renderer(EntityRendererProvider.Context c, boolean horse) {
            super(c,new Body(horse),horse?.55f:.25f);
            texture=Arcana.id("textures/entity/lake/"+(horse?"kelpie":"ramora")+".png");
        }
        @Override public State createRenderState() { return new State(); }
        @Override public Identifier getTextureLocation(State s) { return texture; }
        @Override public void extractRenderState(T e,State s,float dt) { super.extractRenderState(e,s,dt); s.swimming=e instanceof Kelpie k && k.swimForm(); }
    }
    private static final class Body extends EntityModel<State> {
        final boolean horse; final ModelPart body;
        Body(boolean h) { super(mesh(h).bakeRoot()); horse=h; body=root().getChild("body"); }
        static PartDefinition box(PartDefinition p,String n,int v,float x,float y,float z,float w,float h,float d) {
            return p.addOrReplaceChild(n,CubeListBuilder.create().texOffs(0,v).addBox(-w/2,0,-d/2,w,h,d),PartPose.offset(x,y,z));
        }
        static LayerDefinition mesh(boolean horse) {
            var m=new MeshDefinition(); var b=m.getRoot().addOrReplaceChild("body",CubeListBuilder.create(),PartPose.offset(0,24,0));
            if (!horse) {
                for (int i=0;i<3;i++) {
                    var f=box(b,"fish"+i,0,(i-1)*4f,i==1?-5:-3,i==1?-3:2,2.5f,3,9);
                    box(f,"disc",32,0,-.65f,-2,1.8f,.8f,3.5f);
                    box(f,"tail",64,0,-1,5,.8f,4.5f,3);
                    for(int j:new int[]{-1,1}) {
                        box(f,"eye"+j,96,j*1.22f,.4f,-3,.55f,.7f,.8f);
                        box(f,"fin"+j,64,j*1.55f,1.6f,0,1.4f,.55f,2.7f);
                    }
                }
            } else {
                box(b,"trunk",0,0,-17,0,9,8,17);
                var neck=box(b,"neck",0,0,-23,-6,5,10,5);
                var head=box(neck,"head",0,0,-2,-2,5,5,7);
                box(head,"muzzle",32,0,2,-4.8f,4,3.2f,4);
                for(int j:new int[]{-1,1}) {
                    box(head,"eye"+j,96,j*2.45f,1,-2,.7f,.85f,1.2f);
                    box(head,"ear"+j,0,j*1.45f,-2.8f,1,1.3f,3,1.6f);
                }
                for(int i=0;i<4;i++) {
                    box(neck,"weed"+i,64,(i%2==0?-1:1)*1.2f,1+i*1.6f,2+i*.55f,1.5f,4,1.4f);
                    var leg=box(b,"leg"+i,0,(i%2==0?-1:1)*2.9f,-10,i<2?-5.8f:5.8f,2,8,2.4f);
                    box(leg,"hoof",32,0,7.5f,-.4f,2.25f,2.5f,3);
                }
                var tail=box(b,"tail",64,0,-16,8.5f,2.6f,7,2.8f);
                box(tail,"frond",64,0,5,1,2,4,2);
            }
            return LayerDefinition.create(m,128,128);
        }
        @Override public void setupAnim(State s) {
            super.setupAnim(s); float t=s.ageInTicks;
            if (!horse) {
                for (int i=0;i<3;i++) { var f=body.getChild("fish"+i); f.yRot=Mth.sin(t*.22f+i)*.15f; f.getChild("tail").yRot=Mth.sin(t*.4f+i)*.42f; }
            } else {
                body.getChild("neck").xRot=s.swimming?-.62f:-.12f;
                body.getChild("tail").xRot=s.swimming?.95f:.23f;
                body.getChild("tail").zRot=.14f*Mth.sin(t*.16f);
                for(int i=0;i<4;i++) body.getChild("leg"+i).xRot=(s.swimming?.98f:0)+Mth.sin(t*.17f+i*2)* (s.swimming?.34f:.10f);
            }
        }
    }
}
