package dev.mcharry.arcana.client.beast.reserve;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.reserve.*;
import dev.mcharry.arcana.beast.reserve.ReserveBeasts.Kind;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class ReserveBeastClient {
    private ReserveBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(ReserveBeasts.ACROMANTULA,c -> new Renderer(c,Kind.ACROMANTULA,"acromantula"));
        EntityRendererRegistry.register(ReserveBeasts.FIRE_CRAB,c -> new Renderer(c,Kind.FIRE_CRAB,"fire_crab"));
        EntityRendererRegistry.register(ReserveBeasts.BLAST_ENDED_SKREWT,c -> new Renderer(c,Kind.BLAST_ENDED_SKEWT,"blast_ended_skrewt"));
        EntityRendererRegistry.register(ReserveBeasts.ERUMPENT,c -> new Renderer(c,Kind.ERUMPENT,"erumpent"));
    }
    private static final class State extends LivingEntityRenderState {
        ReserveBeast.Phase phase; boolean armor;
    }
    private static final class Renderer extends MobRenderer<ReserveBeast,State,Body> {
        private final Identifier texture;
        Renderer(EntityRendererProvider.Context c,Kind k,String id) {
            super(c,new Body(k),k==Kind.ERUMPENT?.76f:.55f); texture=Arcana.id("textures/entity/reserve/"+id+".png");
        }
        @Override public State createRenderState() { return new State(); }
        @Override public Identifier getTextureLocation(State s) { return texture; }
        @Override public void extractRenderState(ReserveBeast b,State s,float dt) { super.extractRenderState(b,s,dt); s.phase=b.phase(); s.armor=b.armored(); }
    }
    private static final class Body extends EntityModel<State> {
        private final Kind kind; private final ModelPart head,tail,plate,rootBody; private final ModelPart[] legs;
        Body(Kind k) { this(k,mesh(k).bakeRoot()); }
        Body(Kind k,ModelPart root) {
            super(root); kind=k; rootBody=root.getChild("trunk"); head=rootBody.getChild("head"); tail=rootBody.getChild("tail"); plate=rootBody.getChild("plate");
            legs=new ModelPart[k==Kind.ACROMANTULA?8:k==Kind.ERUMPENT?4:6]; for(int i=0;i<legs.length;i++)legs[i]=rootBody.getChild("leg"+i);
        }
        static PartDefinition box(PartDefinition at,String n,int v,float x,float y,float z,float bx,float by,float bz,float w,float h,float d) {
            return at.addOrReplaceChild(n,CubeListBuilder.create().texOffs(0,v).addBox(bx,by,bz,w,h,d),PartPose.offset(x,y,z));
        }
        static LayerDefinition mesh(Kind k) {
            var mesh=new MeshDefinition(); var trunk=mesh.getRoot().addOrReplaceChild("trunk",CubeListBuilder.create(),PartPose.offset(0,24,0));
            PartDefinition head;
            if(k==Kind.ACROMANTULA) {
                box(trunk,"thorax",0,0,-9,0,-4,-3,-5,8,6,9);
                box(trunk,"tail",0,0,-10,4,-6,-5,-1,12,9,12);
                head=box(trunk,"head",0,0,-10,-5,-5,-3,-5,10,6,6);
                for(int i=0;i<8;i++) box(head,"eye"+i,80,(i%4-1.5f)*2,-2.6f+i/4*2,-5.4f,-.7f,0,-.4f,1.4f,1.3f,1);
                for(int s:new int[]{-1,1}) box(head,"fang"+s,100,s*3,2,-4.5f,-.8f,0,-.9f,1.6f,3.6f,2);
                box(trunk,"plate",44,0,-14,8,-3,-1,-2,6,1,5);
            } else if(k==Kind.FIRE_CRAB) {
                box(trunk,"belly",0,0,-5,0,-7,-3,-7,14,6,15);
                var shell=box(trunk,"plate",42,0,-9,0,-7,-3,-7,14,5,14);
                box(shell,"crown",66,0,-3,0,-4,-2,-4,8,3,8);
                for(int i=0;i<4;i++)box(shell,"gem"+i,i%2==0?66:80,(i%2==0?-1:1)*4,-3,(i/2==0?-1:1)*4,-1.5f,-1.7f,-1.5f,3,2,3);
                head=box(trunk,"head",0,0,-6,-7,-3,-2.5f,-4,6,5,5);
                box(trunk,"tail",100,0,-5,7,-2,-2,0,4,4,4);
                for(int s:new int[]{-1,1})box(head,"eye"+s,80,s*2,-2.5f,-3.8f,-.7f,-.8f,-.5f,1.4f,1.4f,1);
            } else if(k==Kind.BLAST_ENDED_SKEWT) {
                box(trunk,"abdomen",0,0,-4,0,-4,-3,-7,8,5,14);
                var armor=box(trunk,"plate",42,0,-7,-2,-6,-3,-5,12,5,8);
                box(armor,"scute",66,0,0,7,-5,-2,-3,10,4,6);
                head=box(trunk,"head",0,0,-5,-6,-3,-2,-3,6,4,5);
                for(int s:new int[]{-1,1})box(head,"clasper"+s,100,s*3,0,-2,-1,-1,-4,2,2,4);
                var tail=box(trunk,"tail",0,0,-5,5,-2,-2,0,4,4,8);
                box(tail,"vent",80,0,0,8,-2.5f,-2,-1,5,4,2);
            } else {
                box(trunk,"chest",0,0,-14,0,-8,-6,-9,16,13,23);
                box(trunk,"plate",42,0,-19,-3,-7,-4,-6,14,6,13);
                head=box(trunk,"head",0,0,-16,-9,-5,-4,-11,10,9,12);
                box(head,"horn",100,0,-3,-9,-1.5f,-7,-2,3,8,4);
                box(head,"tip",80,0,-10,-9,-.7f,-2,-1,1.4f,3,2);
                for(int s:new int[]{-1,1}) {
                    box(head,"ear"+s,42,s*4,-3,0,-1,-4,-1,2,4,3);
                    box(head,"eye"+s,80,s*4.8f,-1,-5,-.6f,-.6f,-1,1.2f,1.4f,2);
                }
                box(trunk,"tail",0,0,-16,14,-1,0,0,2,8,2);
            }
            int pairs=k==Kind.ACROMANTULA?4:k==Kind.ERUMPENT?2:3;
            for(int i=0;i<pairs*2;i++) {
                int side=i%2==0?-1:1, row=i/2; float z=(row-(pairs-1)*.5f)*(k==Kind.ERUMPENT?15:3.5f);
                if(k==Kind.ERUMPENT) box(trunk,"leg"+i,0,side*5,-9,z,-2,0,-2.3f,4,9,4.6f);
                else {
                    int reach=k==Kind.ACROMANTULA?8:4, y=k==Kind.ACROMANTULA?-9:-5;
                    var leg=box(trunk,"leg"+i,0,side*(k==Kind.FIRE_CRAB?6:4),y,z,side<0?-reach:0,-.8f,-.8f,reach,1.6f,1.6f);
                    var tip=leg.addOrReplaceChild("tibia",CubeListBuilder.create().texOffs(0,0).addBox(-.8f,0,-.8f,1.6f,-y,1.6f),PartPose.offsetAndRotation(side*reach,0,0,0,0,-side*.34f));
                }
            }
            return LayerDefinition.create(mesh,128,128);
        }
        @Override public void setupAnim(State s) {
            super.setupAnim(s); boolean warn=s.phase==ReserveBeast.Phase.WARN, act=s.phase==ReserveBeast.Phase.ACTION;
            float t=s.ageInTicks, wave=Mth.sin(t*.45f), step=s.walkAnimationPos*.8f;
            for(int i=0;i<legs.length;i++) {
                int side=i%2==0?-1:1; float beat=Mth.sin(step+(i/2+i%2)*2.4f)*Math.min(1,s.walkAnimationSpeed+.10f);
                if(kind==Kind.ERUMPENT) legs[i].xRot=beat*.65f+(warn&&i<2?wave*.25f:0);
                else { legs[i].yRot=side*((i/2-(legs.length/2-1)*.5f)*.24f+beat*.44f); legs[i].zRot=side*(beat*.18f+(warn&&i<2?-.38f+wave*.14f:0)); }
            }
            head.xRot=kind==Kind.ERUMPENT&&warn?.52f:kind==Kind.ACROMANTULA&&warn?-.20f:.04f*Mth.sin(t*.12f);
            if(kind==Kind.BLAST_ENDED_SKEWT) { plate.visible=s.armor; tail.xRot=warn?-.70f+.13f*wave:act?.15f:-.25f; }
            if(kind==Kind.FIRE_CRAB) { tail.xRot=warn?-.30f+.18f*wave:0; plate.y+=warn?wave*.48f:0; }
            if(act) {
                if(kind==Kind.ERUMPENT) head.xRot=.32f;
                if(kind==Kind.FIRE_CRAB) tail.xRot=-.48f;
                if(kind==Kind.ACROMANTULA) { legs[0].zRot=.65f; legs[1].zRot=-.65f; }
            }
            if(s.phase==ReserveBeast.Phase.REST) { rootBody.y+=.85f; head.xRot=.28f; }
        }
    }
}
