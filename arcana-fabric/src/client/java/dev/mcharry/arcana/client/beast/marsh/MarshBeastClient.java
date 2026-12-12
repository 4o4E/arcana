package dev.mcharry.arcana.client.beast.marsh;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import dev.mcharry.arcana.beast.marsh.*;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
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
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;

public final class MarshBeastClient {
    private MarshBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(MarshBeasts.GRINDYLOW, c -> new Renderer<>(c,"grindylow"));
        EntityRendererRegistry.register(MarshBeasts.PLIMPY, c -> new Renderer<>(c,"plimpy"));
        EntityRendererRegistry.register(MarshBeasts.DUGBOG, c -> new Renderer<>(c,"dugbog"));
    }
    private static final class State extends EntityRenderState {float yaw; int pose; boolean wet,visible;}
    private static final class Renderer<T extends Mob> extends EntityRenderer<T,State> {
        final Creature model; final Identifier skin;
        Renderer(EntityRendererProvider.Context ctx,String id) {super(ctx);model=new Creature(id);skin=net.minecraft.resources.Identifier.fromNamespaceAndPath("arcana","textures/entity/marsh/"+id+".png");}
        @Override public State createRenderState(){return new State();}
        @Override public void extractRenderState(T mob, State s,float tick){super.extractRenderState(mob,s,tick);s.yaw=mob.getYRot(tick);s.wet=mob.isInWater();s.visible=!mob.isInvisible();s.pose=mob instanceof Grindylow g?g.stance():mob instanceof Dugbog d && d.awake()?1:0;}
        @Override public void submit(State s,PoseStack pose,SubmitNodeCollector out,CameraRenderState cam){
            if(s.visible){pose.pushPose();pose.rotateDegrees(Axis.YP,180-s.yaw);pose.scale(-1,-1,1);
                out.submitModel(model,s,pose,RenderTypes.entityTranslucent(skin),s.lightCoords,OverlayTexture.NO_OVERLAY,-1,null,s.outlineColor);pose.popPose();}
            super.submit(s,pose,out,cam);
        }
    }
    private static final class Creature extends Model<State> {
        final String id; final ModelPart left,right,tail;
        Creature(String id){super(mesh(id),RenderTypes::entityTranslucent);this.id=id;left=root().getChild("left");right=root().getChild("right");tail=root().getChild("tail");}
        @Override public void setupAnim(State s){super.setupAnim(s);float w=Mth.sin(s.ageInTicks*.26f);
            switch(id){
                case "grindylow" -> {float reach=s.pose==1?-.8f:s.pose==2?-1.4f:-.22f;left.xRot=reach+.12f*w;right.xRot=reach-.12f*w;left.zRot=s.pose==1?.48f:.15f;right.zRot=-left.zRot;tail.yRot=.25f*w;}
                case "plimpy" -> {left.xRot=w*(s.wet?.55f:.8f);right.xRot=-left.xRot;tail.yRot=.34f*w;}
                default -> {left.xRot=s.pose==1?.38f*w:0;right.xRot=-left.xRot;tail.yRot=s.pose==1?.18f*w:0;}
            }
        }
        static PartDefinition part(PartDefinition p,String n,int band,float x,float y,float z,float w,float h,float d,float px,float py,float pz){
            return p.addOrReplaceChild(n,CubeListBuilder.create().texOffs(0,band*32).addBox(x,y,z,w,h,d),PartPose.offset(px,py,pz));
        }
        static void box(PartDefinition p,String n,int band,float x,float y,float z,float w,float h,float d){part(p,n,band,x,y,z,w,h,d,0,0,0);}
        static ModelPart mesh(String id){var m=new MeshDefinition();var r=m.getRoot();
            switch(id){
                case "grindylow" -> {
                    box(r,"chest",0,-2.8f,-10,-2,5.6f,6,4);box(r,"head",0,-3.4f,-14,-3.4f,6.8f,5,5.7f);
                    part(r,"tail",1,-1.6f,0,0,3.2f,2.3f,6,0,-5,.3f);
                    for(int s:new int[]{-1,1}) {box(r,"horn"+s,1,s*2.5f-.55f,-16,-1.8f,1.1f,3,1.4f);box(r,"eye"+s,2,s*1.65f-.65f,-12.7f,-3.7f,1.3f,1,.5f);
                        var arm=part(r,s<0?"left":"right",0,-.9f,-.5f,-.9f,1.8f,5.6f,1.8f,s*3.2f,-9.8f,0);
                        for(int f=0;f<3;f++) box(arm,"finger"+f,1,-1.1f+f*.85f,4.5f,-.65f,.48f,3.9f+(f==1?1:0),.8f);
                    }
                }
                case "plimpy" -> {
                    box(r,"round_core",0,-3.8f,-9,-3,7.6f,5.8f,6);box(r,"crown",0,-2.8f,-10,-2.2f,5.6f,1.3f,4.4f);box(r,"belly",1,-3,-4.3f,-2.4f,6,2,4.8f);
                    box(r,"muzzle",1,-1.5f,-6.8f,-3.7f,3,1.8f,1);part(r,"tail",1,-1.8f,-1.5f,0,3.6f,3,3,0,-6,2.8f);
                    for(int s:new int[]{-1,1}) {box(r,"iris"+s,2,s*2-.7f,-8,-3.3f,1.4f,1.4f,.5f);
                        var leg=part(r,s<0?"left":"right",1,-.5f,0,-.5f,1,2.3f,1,s*1.9f,-2.6f,0);box(leg,"web",1,-.9f,1.9f,-1.5f,1.8f,.7f,2.2f);}
                }
                default -> {
                    box(r,"log",0,-4.8f,-6,-6,9.6f,4.8f,13);box(r,"snout",0,-4.6f,-4.4f,-9,9.2f,2.8f,4);box(r,"jaw",1,-4,-1.9f,-8.5f,8,1.1f,3.6f);
                    part(r,"tail",0,-2.1f,-1.6f,0,4.2f,2.6f,6,0,-2.9f,6);
                    for(int s:new int[]{-1,1}) {var paw=part(r,s<0?"left":"right",1,-1.4f,0,-1.7f,2.8f,2,4,s*4.8f,-2.1f,-3);box(r,"hind"+s,1,s*4.8f-1.4f,-2,3,2.8f,2,4);
                        box(r,"knot"+s,0,s*3-.9f,-6.6f,-5.8f,1.8f,2.5f,2);box(r,"eye"+s,2,s*3-.65f,-6.2f,-6,1.3f,.8f,.4f);
                        box(r,"moss"+s,3,s*2-1,-6.4f,-2,2,.7f,7);}
                    box(r,"branch",0,2,-8.2f,3,1.8f,2.8f,2.1f);
                }
            } return LayerDefinition.create(m,128,128).bakeRoot();
        }
    }
}
