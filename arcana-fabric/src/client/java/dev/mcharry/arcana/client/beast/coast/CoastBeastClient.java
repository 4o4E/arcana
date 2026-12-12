package dev.mcharry.arcana.client.beast.coast;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.coast.*;
import dev.mcharry.arcana.beast.coast.CoastBeasts.Kind;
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

public final class CoastBeastClient {
    private CoastBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(CoastBeasts.MURTLAP,c -> new Renderer(c,Kind.MURTLAP));
        EntityRendererRegistry.register(CoastBeasts.CLABBERT,c -> new Renderer(c,Kind.CLABBERT));
        EntityRendererRegistry.register(CoastBeasts.BILLYWIG,c -> new Renderer(c,Kind.BILLYWIG));
        EntityRendererRegistry.register(CoastBeasts.GLUMBUMBLE,c -> new Renderer(c,Kind.GLUMBUMBLE));
    }
    private static final Identifier ATLAS=Arcana.id("textures/entity/coast/coast_palette.png");
    static final class State extends EntityRenderState { int signal; float yaw; boolean visible,free; }
    static final class Renderer extends EntityRenderer<CoastBeast,State> {
        final Kind kind; final Shape body,extra;
        Renderer(EntityRendererProvider.Context c,Kind k) { super(c); kind=k; body=new Shape(k,false); extra=(k==Kind.CLABBERT||k==Kind.BILLYWIG)?new Shape(k,true):null; }
        @Override public State createRenderState() {return new State();}
        @Override public void extractRenderState(CoastBeast e,State s,float pt) {super.extractRenderState(e,s,pt);s.yaw=e.getYRot(pt);s.visible=!e.isInvisible();s.signal=e.signal();s.free=!e.isNoAi();}
        @Override public void submit(State s,PoseStack p,SubmitNodeCollector c,CameraRenderState camera) {
            if(s.visible) {
                p.pushPose();p.rotateDegrees(Axis.YP,180-s.yaw);p.scale(-1,-1,1);
                c.submitModel(body,s,p,RenderTypes.entityTranslucent(ATLAS),s.lightCoords,OverlayTexture.NO_OVERLAY,-1,null,s.outlineColor);
                if(extra!=null && s.signal>0) {
                    boolean lamp=kind==Kind.CLABBERT;
                    int alpha=lamp?(int)(Math.min(1,s.signal/14f)*(175+75*Math.sin(s.ageInTicks*.7))):175;
                    c.order(1).submitModel(extra,s,p,RenderTypes.entityTranslucent(ATLAS),lamp?0xf000f0:s.lightCoords,OverlayTexture.NO_OVERLAY,(alpha<<24)|0xffffff,null,s.outlineColor);
                }
                p.popPose();
            }
            super.submit(s,p,c,camera);
        }
    }
    static final class Shape extends Model<State> {
        final Kind kind; final boolean extra;
        Shape(Kind k,boolean overlay) { super(bake(k,overlay),RenderTypes::entityTranslucent);kind=k;extra=overlay; }
        @Override public void setupAnim(State s) {
            super.setupAnim(s); if(extra||!s.free) return;
            if(kind==Kind.BILLYWIG||kind==Kind.GLUMBUMBLE) {
                float a=(float)Math.sin(s.ageInTicks*(kind==Kind.BILLYWIG?1.7:1.1))*.48f;
                if(kind==Kind.BILLYWIG && s.signal>0) a=.12f;
                root().getChild("wingL").zRot=a;root().getChild("wingR").zRot=-a;
            }
        }
        // Each 48x32 swatch on the atlas has its own material. Coordinates are in sixteenths of a block.
        static void box(PartDefinition r,String name,int color,float x,float y,float z,float w,float h,float d,float pitch,float roll) {
            r.addOrReplaceChild(name,CubeListBuilder.create().texOffs(color%4*48,color/4*32).addBox(-w/2,-h/2,-d/2,w,h,d),PartPose.offsetAndRotation(x,y,z,pitch,0,roll));
        }
        static void b(PartDefinition r,String n,int c,float x,float y,float z,float w,float h,float d) {box(r,n,c,x,y,z,w,h,d,0,0);}
        static ModelPart bake(Kind k,boolean overlay) {
            MeshDefinition mesh=new MeshDefinition();var r=mesh.getRoot();
            if(overlay && k==Kind.CLABBERT) b(r,"beacon",8,0,-9.2f,-5.85f,2.6f,2.3f,1.7f);
            else if(overlay) {
                b(r,"cork",0,0,-9.4f,0,5.2f,1,5.2f);b(r,"glass",11,0,-4.8f,0,8,8,8);
            } else switch(k) {
                case MURTLAP -> {
                    b(r,"rump",0,0,-3,1,7,4,9);b(r,"muzzle",1,0,-3.3f,-4.5f,4.5f,3.2f,4.5f);b(r,"nose",2,0,-3,-7,2,1.2f,1);
                    box(r,"tail",1,0,-2,8,1,1,6,-.25f,.1f);
                    for(int i=0;i<9;i++) box(r,"frond"+i,i%2==0?3:4,(i%3-1)*1.9f,-5.8f,1+(i/3-1)*2,1.05f,2.8f+i%2,1,.18f*(i/3-1),.28f*(i%3-1));
                    for(int side:new int[]{-1,1}) { b(r,"ear"+side,1,side*2,-5.2f,-3.6f,1.6f,2,1);b(r,"eye"+side,2,side*2.18f,-3.8f,-5.4f,.45f,.9f,.9f); for(int i=0;i<2;i++) b(r,"paw"+side+i,1,side*2.7f,-.8f,3-i*6,1.3f,1.5f,2.3f); }
                }
                case CLABBERT -> {
                    b(r,"chest",5,0,-5,1.3f,6,6,6);b(r,"face",6,0,-8,-2.7f,7.6f,4.7f,6);b(r,"jaw",7,0,-6.1f,-3.5f,6,1.6f,4.5f);b(r,"brow",3,0,-9.2f,-5.5f,2.4f,2,1.6f);
                    for(int s:new int[]{-1,1}) {box(r,"arm"+s,6,s*4.5f,-3.6f,-2,1.9f,6.5f,2,-.29f,-s*.21f);b(r,"palm"+s,7,s*5,-1,-3.6f,2.6f,1,2.8f);box(r,"haunch"+s,5,s*3.5f,-2.4f,3,3.2f,3.6f,5,-.35f,0);b(r,"toe"+s,7,s*3.8f,-.65f,2,2.3f,1,4);b(r,"eye"+s,2,s*2.45f,-9.1f,-5.65f,1.1f,1.5f,1);}
                }
                case BILLYWIG -> {
                    b(r,"shell",9,0,-4.1f,0,3,4.5f,3.4f);b(r,"head",10,0,-6.7f,-.4f,3.6f,2,3);b(r,"sting",2,0,-1.15f,.2f,.8f,2,.8f);
                    for(int s:new int[]{-1,1}) {box(r,s<0?"wingL":"wingR",11,s*2.3f,-7.75f,0,4.4f,.5f,1.65f,0,0);b(r,"eye"+s,2,s*1.14f,-6.8f,-1.9f,.85f,.85f,.6f);}
                }
                case GLUMBUMBLE -> {
                    b(r,"down",12,0,-3.1f,.5f,6,4.2f,6);b(r,"collar",13,0,-3.4f,-1.5f,6.4f,4.5f,2);b(r,"face",14,0,-3,-3,4,3.4f,2.3f);
                    for(int s:new int[]{-1,1}) {box(r,s<0?"wingL":"wingR",11,s*2.7f,-5.3f,1.5f,3.7f,.7f,4.6f,-.15f,s*.3f);box(r,"feeler"+s,2,s*1.35f,-5.5f,-3.4f,.6f,2,.6f,-.32f,s*.25f);b(r,"eye"+s,2,s*1.35f,-3.6f,-4.1f,1,1,.6f); for(int i=0;i<3;i++) b(r,"leg"+s+i,14,s*2.3f,-.8f,2.3f-i*1.7f,.65f,1.4f,.75f);}
                }
            }
            return LayerDefinition.create(mesh,192,128).bakeRoot();
        }
    }
}
