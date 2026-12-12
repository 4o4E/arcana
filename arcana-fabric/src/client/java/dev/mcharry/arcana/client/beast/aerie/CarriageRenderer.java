package dev.mcharry.arcana.client.beast.aerie;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.aerie.ThestralCarriage;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** The coach and harness remain visible even when its draught animal is not. */
final class CarriageRenderer extends EntityRenderer<ThestralCarriage,CarriageRenderer.State> {
    private static final Identifier TEXTURE=Arcana.id("textures/entity/aerie/thestral_carriage.png");
    private final Coach model=new Coach();
    CarriageRenderer(EntityRendererProvider.Context c){super(c);}
    static final class State extends EntityRenderState {float yaw,roll;}
    @Override public State createRenderState(){return new State();}
    @Override public void extractRenderState(ThestralCarriage cart,State s,float dt){
        super.extractRenderState(cart,s,dt); s.yaw=cart.heading();
        Vec3 forward=Vec3.directionFromRotation(0,s.yaw);
        s.roll=(float)(cart.getPosition(dt).dot(forward)*16/5.5 % (2*Math.PI));
    }
    @Override public void submit(State s,PoseStack pose,SubmitNodeCollector out,CameraRenderState camera){
        pose.pushPose();pose.rotateDegrees(Axis.YP,180-s.yaw);pose.scale(-1,-1,1);
        out.submitModel(model,s,pose,RenderTypes.entityCutout(TEXTURE),s.lightCoords,OverlayTexture.NO_OVERLAY,-1,null,s.outlineColor);
        pose.popPose();super.submit(s,pose,out,camera);
    }
    private static final class Coach extends Model<State>{
        Coach(){super(mesh(),RenderTypes::entityCutout);}
        @Override public void setupAnim(State s){
            super.setupAnim(s);
            for(int i=0;i<4;i++)root().getChild("wheel"+i).xRot=s.roll;
        }
        static PartDefinition box(PartDefinition parent,String name,int row,float x,float y,float z,float w,float h,float d,float rotation){
            return parent.addOrReplaceChild(name,CubeListBuilder.create().texOffs(0,row*64).addBox(-w/2,-h/2,-d/2,w,h,d),PartPose.offsetAndRotation(x,y,z,rotation,0,0));
        }
        static ModelPart mesh(){
            var mesh=new MeshDefinition();var r=mesh.getRoot();
            box(r,"floor",0,0,-7,0,19,3,25,0);
            box(r,"velvet",2,0,-10.5f,2,16,4,11,0);
            box(r,"back",2,0,-16,8,17,12,3,.12f);
            box(r,"crest",1,0,-22,9,19,1.4f,3,0);
            box(r,"dash",0,0,-12,-11,19,7,2,-.18f);
            for(int side:new int[]{-1,1}){
                box(r,"panel"+side,0,side*9,-11,0,2,7,24,0);
                box(r,"trim"+side,1,side*9,-15,0,2.3f,1.2f,24,0);
                box(r,"shaft"+side,0,side*6,-12,-21,1.2f,1.4f,25,-.23f);
                box(r,"ferrule"+side,1,side*6,-14.6f,-32,1.7f,2,3,-.23f);
                box(r,"lamp"+side,3,side*9,-18,-10,2.7f,5,2.7f,0);
                box(r,"hood"+side,1,side*9,-21,-10,3.6f,1.2f,3.6f,0);
            }
            for(int i=0;i<4;i++){
                var wheel=box(r,"wheel"+i,1,i%2==0?-11:11,-5.5f,i<2?-7:7,3,2.6f,2.6f,0);
                for(int j=0;j<12;j++){
                    float a=(float)(j*Math.PI/6);
                    box(wheel,"rim"+j,0,0,(float)Math.cos(a)*5,(float)Math.sin(a)*5,1.8f,1.2f,2.9f,a);
                    if(j<3)box(wheel,"spoke"+j,1,0,0,0,.9f,.7f,9,a*2);
                }
            }
            return LayerDefinition.create(mesh,128,256).bakeRoot();
        }
    }
}
