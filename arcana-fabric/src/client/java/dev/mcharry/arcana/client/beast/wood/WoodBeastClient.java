package dev.mcharry.arcana.client.beast.wood;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.wood.WoodBeast;
import dev.mcharry.arcana.beast.wood.WoodBeasts;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class WoodBeastClient {
    private WoodBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(WoodBeasts.NIFFLER,c->new Renderer<>(c,0,"niffler",.29f));
        EntityRendererRegistry.register(WoodBeasts.BOWTRUCKLE,c->new Renderer<>(c,1,"bowtruckle",.15f));
        EntityRendererRegistry.register(WoodBeasts.PUFFSKEIN,c->new Renderer<>(c,2,"puffskein",.23f));
        EntityRendererRegistry.register(WoodBeasts.MOONCALF,c->new Renderer<>(c,3,"mooncalf",.32f));
    }
    private static final class State extends LivingEntityRenderState { int action; }
    private static final class Renderer<T extends WoodBeast> extends MobRenderer<T,State,Body> {
        private final Identifier skin;
        Renderer(EntityRendererProvider.Context ctx,int kind,String name,float shadow){super(ctx,new Body(kind),shadow);skin=Arcana.id("textures/entity/wood/"+name+".png");}
        @Override public State createRenderState(){return new State();}
        @Override public Identifier getTextureLocation(State s){return skin;}
        @Override public void extractRenderState(T e, State s,float t){super.extractRenderState(e,s,t);s.action=e.isNoAi()?0:e.beastPose();}
    }
    private static final class Body extends EntityModel<State> {
        final int kind; final ModelPart torso,head; final ModelPart[] legs=new ModelPart[4];
        Body(int kind){super(bake(kind));this.kind=kind;torso=root().getChild("body");head=torso.getChild("head");for(int i=0;i<4;i++)legs[i]=torso.getChild("leg"+i);}
        @Override public void setupAnim(State s){
            super.setupAnim(s); float t=s.ageInTicks, amp=Math.min(1,s.walkAnimationSpeed), stride=s.walkAnimationPos*.95f;
            head.yRot=Mth.clamp(s.yRot,-45,45)*.012f; head.xRot=Mth.clamp(s.xRot,-40,40)*.012f;
            for(int i=0;i<4;i++) legs[i].xRot+=Mth.cos(stride+(i==0||i==3?0:3.14159f))*amp*.75f;
            if(kind==0){if(s.action==1){head.xRot+=.22f+Mth.sin(t*.65f)*.12f;}if(s.action==2){torso.xRot-=.10f;legs[0].xRot-=.35f;legs[1].xRot-=.35f;}}
            if(kind==1){torso.zRot=Mth.sin(t*(s.action==2?.45f:.07f))*(s.action==2?.13f:.035f);legs[0].zRot+=s.action==2?.95f:s.action==3?.38f:.16f;legs[1].zRot-=s.action==2?.95f:s.action==3?.38f:.16f;}
            if(kind==2){torso.zRot=Mth.sin(stride)*amp*.55f;torso.y-=Math.abs(Mth.sin(stride))*amp*1.1f;if(s.action>=2){torso.yScale=.78f;torso.xScale=1.12f;head.xRot+=.23f;}}
            if(kind==3&&s.action==1){
                float sway=Mth.sin(t*.29f);
                torso.y-=Math.abs(sway)*1.6f; torso.zRot+=sway*.14f; head.xRot-=.21f;
                legs[0].xRot-=.58f+.26f*sway; legs[1].xRot-=.58f-.26f*sway;
            }
        }
        static PartDefinition joint(PartDefinition p,String name,float x,float y,float z){return p.addOrReplaceChild(name,CubeListBuilder.create(),PartPose.offset(x,y,z));}
        static void box(PartDefinition p,String name,int mat,float x,float y,float z,float w,float h,float d){p.addOrReplaceChild(name,CubeListBuilder.create().texOffs(mat%4*64,mat/4*32).addBox(x,y,z,w,h,d),PartPose.ZERO);}
        static void twig(PartDefinition p,String name,int mat,float x,float y,float z,float w,float h,float d,float tilt){p.addOrReplaceChild(name,CubeListBuilder.create().texOffs(mat%4*64,mat/4*32).addBox(-w/2,-h,-d/2,w,h,d),PartPose.offsetAndRotation(x,y,z,0,0,tilt));}
        static ModelPart bake(int k){
            var mesh=new MeshDefinition();var body=joint(mesh.getRoot(),"body",0,24,0); PartDefinition head;
            if(k==0){ // broad flat bill, five-toed digging paws, warm belly pouch and a tapered tail
                box(body,"back",0,-3.9f,-7,-3.5f,7.8f,5.6f,8.5f);box(body,"pouch",1,-2.9f,-5,-4.15f,5.8f,3.5f,2.2f);
                box(body,"pouch_lip",5,-2.6f,-5.35f,-4.4f,5.2f,.65f,1.2f);box(body,"tail",0,-1.7f,-4,4.5f,3.4f,2.4f,3.4f);box(body,"tail_tip",0,-1,-3.65f,7,2,1.8f,2);
                head=joint(body,"head",0,-6,-3);box(head,"skull",0,-3.15f,-3.1f,-3,6.3f,4.9f,5);box(head,"bill",2,-2.05f,-.7f,-5.55f,4.1f,1.5f,3.4f);box(head,"bill_tip",1,-2.15f,.28f,-5.65f,4.3f,.55f,2.4f);
                for(int s:new int[]{-1,1}){box(head,"eye"+s,3,s*2.32f-.54f,-2.1f,-3.13f,1.08f,1.08f,.45f);box(head,"glint"+s,4,s*2.32f-.2f,-1.99f,-3.27f,.42f,.39f,.2f);box(head,"nose"+s,5,s*1.02f-.22f,-.78f,-4.81f,.44f,.24f,.76f);}
            }else if(k==1){ // ragged leaf crown, split twigs and narrow bark limbs
                box(body,"trunk",0,-.95f,-8.5f,-.85f,1.9f,5.8f,1.7f);twig(body,"spur",5,0,-5,.4f,.7f,3.3f,.7f,-.57f);
                head=joint(body,"head",0,-8,0);box(head,"face",1,-1.55f,-2.9f,-1,3.1f,3.1f,2);twig(head,"crestL",6,-.5f,-2.7f,0,1.45f,3.3f,.5f,-.55f);twig(head,"crestR",7,.6f,-2.6f,.2f,1.05f,2.65f,.5f,.37f);
                for(int s:new int[]{-1,1}) {box(head,"eye"+s,3,s*.8f-.35f,-1.95f,-1.12f,.7f,.85f,.36f);box(head,"iris"+s,4,s*.8f-.15f,-1.9f,-1.22f,.23f,.22f,.16f);}
            }else if(k==2){
                box(body,"fleece",0,-3.85f,-6.5f,-3.5f,7.7f,5.8f,7);box(body,"crown",1,-2.95f,-7.25f,-2.65f,5.9f,1.3f,5.3f);box(body,"ruff",1,-3.25f,-2.2f,-3.35f,6.5f,1.9f,6.7f);
                head=joint(body,"head",0,-3.5f,-3.3f);box(head,"mask",1,-2.4f,-1.65f,-.65f,4.8f,3.1f,1.25f);box(head,"button",2,-.62f,-.04f,-1.18f,1.24f,.85f,.8f);
                for(int s:new int[]{-1,1}){box(head,"eye"+s,3,s*1.34f-.48f,-1.1f,-.82f,.96f,1.1f,.35f);box(head,"glint"+s,4,s*1.34f-.14f,-.99f,-.97f,.32f,.28f,.2f);twig(body,"tuft"+s,6,s*2,-6.2f,.2f,1.8f,1.75f,1.4f,s*.35f);}
            }else{
                box(body,"back",0,-3.5f,-10,-3.5f,7,5.6f,9);box(body,"breast",1,-2.8f,-9.4f,-3.9f,5.6f,4.8f,3);
                box(body,"neck",1,-1.5f,-16,-3,3,7.4f,3.1f);box(body,"tail",6,-.7f,-8.2f,5,.0f+1.4f,4,1.3f);
                head=joint(body,"head",0,-16,-1.7f);box(head,"skull",0,-3.4f,-4,-2.7f,6.8f,4.6f,4.8f);box(head,"muzzle",1,-2,-.9f,-3.5f,4,1.9f,2.3f);
                for(int s:new int[]{-1,1}){float x=s*2.18f;box(head,"orb"+s,4,x-1.3f,-3.9f,-3.16f,2.6f,2.8f,1.7f);box(head,"iris"+s,2,x-.94f,-3.55f,-3.37f,1.88f,2.1f,.65f);box(head,"pupil"+s,3,x-.51f,-3.25f,-3.59f,1.02f,1.55f,.4f);box(head,"glint"+s,4,x-.4f,-3.29f,-3.66f,.45f,.44f,.14f);twig(head,"ear"+s,6,s*2.7f,-2.9f,.6f,1.8f,2.5f,1.3f,s*.8f);}
            }
            for(int i=0;i<4;i++){
                int side=i%2==0?-1:1;boolean front=i<2;
                if(k==1){var limb=joint(body,"leg"+i,side*(front?1:.53f),front?-7.6f:-3.3f,0);box(limb,"stem",0,-.39f,0,-.38f,.78f,front?4.25f:3.1f,.76f);twig(limb,"fork",5,0,front?4.7f:3.2f,-.25f,.36f,1.55f,.4f,side*.54f);}
                else {float x=k==2?2:k==3?2.15f:2.57f;float y=k==3?-5.4f:k==2?-1.55f:-2.7f;var limb=joint(body,"leg"+i,side*x,y,front?-2:3);box(limb,"leg",k==3?0:1,-.78f,0,-.75f,1.56f,-y-.45f,1.5f);float wid=k==3?2.9f:1.95f;box(limb,"foot",5,-wid/2,-y-.8f,-1.57f,wid,.8f,2.5f);if(k==0)for(int c=0;c<3;c++)box(limb,"claw"+c,7,-.78f+c*.63f,-y-.43f,-1.93f,.3f,.34f,.8f);}
            }
            return LayerDefinition.create(mesh,256,64).bakeRoot();
        }
    }
}
