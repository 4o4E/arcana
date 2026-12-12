package dev.mcharry.arcana.client.beast.aerie;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.aerie.*;
import dev.mcharry.arcana.beast.aerie.AerieBeasts.Kind;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class AerieBeastClient {
    private AerieBeastClient() {}
    public static void init(){
        EntityRendererRegistry.register(ThestralCarriage.TYPE,CarriageRenderer::new);
        for(Kind k:Kind.values())EntityRendererRegistry.register(k.type,c->new Renderer(c,k));
    }
    private static final class State extends LivingEntityRenderState { int phase; }
    private static final class Renderer extends MobRenderer<AerieBeast,State,Body>{
        private final Identifier texture;
        Renderer(EntityRendererProvider.Context c,Kind k){super(c,new Body(k),k==Kind.JOBBERKNOLL?.15f:k==Kind.PHOENIX?.32f:.68f);texture=Arcana.id("textures/entity/aerie/"+k.id+".png");}
        @Override public boolean shouldRender(AerieBeast mob,Frustum frustum,double x,double y,double z,float dt){return (mob.kind!=Kind.THESTRAL||AerieBeasts.canSeeThestral(Minecraft.getInstance().player))&&super.shouldRender(mob,frustum,x,y,z,dt);}
        @Override public State createRenderState(){return new State();}
        @Override public Identifier getTextureLocation(State state){return texture;}
        @Override public void extractRenderState(AerieBeast e,State s,float dt){super.extractRenderState(e,s,dt);s.phase=e.posture();}
    }
    private static final class Body extends EntityModel<State>{
        final Kind k;final ModelPart trunk,head,tail;final ModelPart[] wings,legs;
        Body(Kind k){this(k,mesh(k).bakeRoot());}
        Body(Kind k,ModelPart root){super(root);this.k=k;trunk=root.getChild("trunk");head=trunk.getChild("head");tail=trunk.getChild("tail");wings=new ModelPart[k==Kind.THUNDERBIRD?6:2];legs=new ModelPart[k==Kind.THESTRAL?4:2];for(int i=0;i<wings.length;i++)wings[i]=trunk.getChild("wing"+i);for(int i=0;i<legs.length;i++)legs[i]=trunk.getChild("leg"+i);}
        static PartDefinition box(PartDefinition p,String n,int stripe,float x,float y,float z,float bx,float by,float bz,float w,float h,float d,float rx,float ry,float rz){return p.addOrReplaceChild(n,CubeListBuilder.create().texOffs(0,stripe*32).addBox(bx,by,bz,w,h,d),PartPose.offsetAndRotation(x,y,z,rx,ry,rz));}
        static PartDefinition box(PartDefinition p,String n,int stripe,float x,float y,float z,float w,float h,float d){return box(p,n,stripe,x,y,z,-w/2,-h/2,-d/2,w,h,d,0,0,0);}
        static LayerDefinition mesh(Kind k){var m=new MeshDefinition();var b=m.getRoot().addOrReplaceChild("trunk",CubeListBuilder.create(),PartPose.offset(0,24,0));PartDefinition h;
            if(k==Kind.THESTRAL){
                box(b,"ribcage",0,0,-18,0,8,8,18);box(b,"withers",1,0,-21,-5,6,5,8);box(b,"croup",0,0,-18,9,7,7,6);
                for(int i=0;i<5;i++)for(int s:new int[]{-1,1})box(b,"rib"+i+"_"+s,1,s*3.9f,-18,-6+i*2.65f,-.45f,-2.6f,-.55f,.9f,5.2f,1.1f,-.25f,0,s*.10f);
                box(b,"neck",0,0,-22,-7,-2.3f,-8,-2.5f,4.6f,9,5,.48f,0,0);h=box(b,"head",1,0,-29,-11,5,5,7);box(h,"muzzle",0,0,1,-4.5f,3.9f,3.8f,5);box(b,"tail",0,0,-19,10,-.9f,0,0,1.8f,12,2,.41f,0,0);
                for(int i=0;i<4;i++){int s=i%2==0?-1:1;var l=box(b,"leg"+i,0,s*3,-16,i<2?-6:8,-1.15f,0,-1.3f,2.3f,8,2.6f,0,0,0);box(l,"shin",1,0,11,0,1.45f,7,1.55f);box(l,"hoof",0,0,15.1f,-.45f,2.2f,1.8f,3);}
                for(int i=0;i<2;i++){int s=i==0?-1:1;box(h,"ear"+i,0,s*1.6f,-2.3f,1,-.65f,-3,0,1.3f,3,1.2f,0,0,s*.22f);
                    var wing=box(b,"wing"+i,1,s*3.4f,-21,-4,s<0?-10:0,-.65f,-.7f,10,1.3f,1.4f,0,0,0);
                    for(int j=0;j<5;j++){float d=13-j*1.8f;box(wing,"membrane"+j,2,s*(2+j*2.9f),0,0,s<0?-3:0,-.26f,0,3.1f,.52f,d,0,-s*.22f,0);box(wing,"spar"+j,1,s*(2+j*2.9f),-.3f,0,-.33f,-.24f,0,.66f,.48f,d,0,-s*.22f,0);}}
            }else{
                boolean small=k==Kind.JOBBERKNOLL,storm=k==Kind.THUNDERBIRD;
                box(b,"breast",0,0,-7,-.5f,small?6:6.6f,small?6:7,small?7.5f:9);
                box(b,"bib",1,0,-7.4f,-4,4.8f,5,2.5f);h=box(b,"head",0,0,-12,-3.3f,small?5.8f:5,5,5.6f);
                box(h,"beak",3,0,-.1f,-3.6f,small?1.8f:2.6f,1.8f,small?2.4f:3.8f);if(!small){box(h,"hook",3,0,.85f,-5.15f,1.6f,1.8f,1);for(int j=-1;j<=1;j++)box(h,"crest"+j,1,j*1.3f,-2,1,-.48f,-3+Math.abs(j),0,.96f,4-Math.abs(j),1.4f,-.52f,0,.22f*j);}
                var tail=box(b,"tail",2,0,-6.1f,3,-2,-.8f,0,4,1.6f,4,0,0,0);for(int j=-2;j<=2;j++){float d=small?4:storm?7:14;box(tail,"plume"+j,j%2==0?1:2,j*.9f,0,2,-.78f,-.38f,0,1.55f,.76f,d-Math.abs(j)*1.25f,0,.14f*j,0);}
                for(int i=0;i<(storm?6:2);i++){int s=i%2==0?-1:1,row=i/2;float span=(small?5:storm?10:9)-1.7f*row;var wing=box(b,"wing"+i,row%2==0?0:1,s*2.8f,-9+row*.3f,-2+row*3.2f,s<0?-span:0,-.65f,-1.2f,span,1.3f,3.3f,0,0,0);
                    for(int j=0;j<4;j++)box(wing,"primary"+j,j%2==0?2:1,s*span*(.3f+j*.22f),.12f,1,s<0?-1.8f:0,-.36f,0,1.8f,.72f,(small?3:6)+j*.48f,0,s*(.20f+j*.10f),0);}
                for(int i=0;i<2;i++){int s=i==0?-1:1;var l=box(b,"leg"+i,3,s*1.6f,-4,0,-.48f,0,-.48f,.96f,3.5f,.96f,0,0,0);for(int j=-1;j<=1;j++)box(l,"talon"+j,3,0,3.55f,0,-.26f,-.24f,-2.4f,.52f,.48f,2.65f,0,.28f*j,0);}
            }
            for(int i=0;i<2;i++)box(h,"eye"+i,4,(i==0?-1:1)*(k==Kind.JOBBERKNOLL?2.9f:2.5f),-.75f,-1,.66f,1.05f,1.4f);
            return LayerDefinition.create(m,128,160);
        }
        @Override public void setupAnim(State s){super.setupAnim(s);float t=s.ageInTicks;boolean airborne=s.phase==AerieBeast.FLIGHT||s.phase==AerieBeast.RETURN||s.phase==AerieBeast.CHARGING||s.phase==AerieBeast.GUST;
            float scale=k==Kind.THUNDERBIRD?1.55f:k==Kind.JOBBERKNOLL?.51f:1;boolean young=s.phase==AerieBeast.CHICK||s.phase==AerieBeast.EMBERS;if(young)scale*=.47f;trunk.xScale=trunk.yScale=trunk.zScale=scale;
            head.yRot=s.yRot*.012f;head.xRot=s.xRot*.012f;head.zRot=s.phase==AerieBeast.LISTEN||s.phase==AerieBeast.ARCHIVE?.42f*Mth.sin(t*.1f):0;
            for(int i=0;i<wings.length;i++){int sign=i%2==0?-1:1;float beat=Mth.sin(t*(k==Kind.THESTRAL?.19f:.31f)-i/2*.55f);wings[i].zRot=sign*(airborne?-.17f+.49f*beat:.85f+.045f*Mth.sin(t*.09f));wings[i].yRot=sign*(airborne?-.18f:-(k==Kind.THUNDERBIRD?.82f:1.02f));}
            for(int i=0;i<legs.length;i++)legs[i].xRot=airborne?.50f:Mth.sin(s.walkAnimationPos*.65f+(i%2+i/2)*3.14f)*s.walkAnimationSpeed*.5f;
            tail.xRot=young?-.6f:.12f+.10f*Mth.sin(t*.12f);tail.visible=!young;
        }
    }
}
