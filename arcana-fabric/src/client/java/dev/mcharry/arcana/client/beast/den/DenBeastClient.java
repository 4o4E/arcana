package dev.mcharry.arcana.client.beast.den;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.beast.den.*;
import dev.mcharry.arcana.beast.den.DenBeasts.Kind;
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

/** Three custom articulated silhouettes; nothing is rendered by spawning a proxy mob. */
public final class DenBeastClient {
    private DenBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(DenBeasts.BASILISK,c->new Renderer(c,Kind.BASILISK));
        EntityRendererRegistry.register(DenBeasts.DRAGON,c->new Renderer(c,Kind.DRAGON));
        EntityRendererRegistry.register(DenBeasts.NUNDU,c->new Renderer(c,Kind.NUNDU));
    }
    static final class State extends EntityRenderState { float yaw; boolean visible, alert, performing; }
    private static final class Renderer extends EntityRenderer<DenBeast,State> {
        private final Body model; private final Identifier texture;
        Renderer(EntityRendererProvider.Context c,Kind k) { super(c); model=new Body(k); texture=Identifier.fromNamespaceAndPath("arcana","textures/entity/den/"+k.id+".png"); }
        @Override public State createRenderState() { return new State(); }
        @Override public void extractRenderState(DenBeast beast,State s,float partial) {
            super.extractRenderState(beast,s,partial); s.yaw=beast.getYRot(partial); s.visible=!beast.isInvisible();
            s.alert=switch(beast.stage()) { case WARNING, COVER, GUARD, WIND -> true; default -> false; };
            s.performing=switch(beast.stage()) { case DRILL, RESCUE, RETRIEVE, ESCAPE -> true; default -> false; };
        }
        @Override public void submit(State s,PoseStack pose,SubmitNodeCollector out,CameraRenderState cam) {
            if(s.visible) { pose.pushPose(); pose.rotateDegrees(Axis.YP,180-s.yaw); pose.scale(-1,-1,1);
                out.submitModel(model,s,pose,RenderTypes.entityCutout(texture),s.lightCoords,OverlayTexture.NO_OVERLAY,-1,null,s.outlineColor); pose.popPose(); }
            super.submit(s,pose,out,cam);
        }
    }
    private static final class Body extends Model<State> {
        private final Kind kind;
        Body(Kind k) { super(bake(k),RenderTypes::entityCutout); kind=k; }
        @Override public void setupAnim(State s) {
            super.setupAnim(s); float wave=Mth.sin(s.ageInTicks*.14f), beat=Mth.sin(s.ageInTicks*.32f);
            var head=root().getChild("head"); head.yRot+=wave*(kind==Kind.BASILISK?.15f:.05f);
            head.xRot+=s.alert?-.15f:s.performing?(kind==Kind.DRAGON?.22f:-.09f):wave*.025f;
            root().getChild("tail").yRot+=wave*(kind==Kind.NUNDU?.30f:.12f);
            if(kind==Kind.DRAGON) for(int side:new int[]{-1,1}) root().getChild("wing"+side).zRot+=side*(s.alert?-.52f:s.performing?-.32f+beat*.13f:wave*.065f);
            if(kind==Kind.NUNDU) { var ruff=head.getChild("ruff"); float v=s.alert?1.20f:s.performing?1.15f+.06f*beat:1+.03f*wave; ruff.xScale=ruff.yScale=ruff.zScale=v; }
            if(kind==Kind.BASILISK) head.zRot+=s.alert?beat*.11f:wave*.045f;
        }
        // Texture rows are skin, underside, ornament and eye; boxes use a centred pivot.
        private static PartDefinition box(PartDefinition p,String n,int row,float x,float y,float z,float w,float h,float d,float rx,float ry,float rz) {
            return p.addOrReplaceChild(n,CubeListBuilder.create().texOffs(0,row*32).addBox(-w/2,-h/2,-d/2,w,h,d),PartPose.offsetAndRotation(x,y,z,rx,ry,rz));
        }
        private static PartDefinition box(PartDefinition p,String n,int row,float x,float y,float z,float w,float h,float d) { return box(p,n,row,x,y,z,w,h,d,0,0,0); }
        private static ModelPart bake(Kind k) {
            MeshDefinition mesh=new MeshDefinition(); var r=mesh.getRoot(); PartDefinition head;
            switch(k) {
                case BASILISK -> {
                    // A low loop of scales coils up into a raised, hooded neck.
                    for(int i=0;i<10;i++) { double a=i*Math.PI/5; box(r,"coil"+i,0,(float)Math.cos(a)*7,-3,(float)Math.sin(a)*7+2,6,5.5f,6,0,(float)-a,0); }
                    box(r,"tail",1,7,-2,9,3,3,10,0,.45f,0);
                    box(r,"neck",0,0,-10,-4,6,15,5,-.22f,0,0);
                    head=box(r,"head",0,0,-20,-7,9,5,9); box(head,"jaw",1,0,1.7f,-3,7,2,6);
                    for(int s:new int[]{-1,1}) { box(head,"hood"+s,2,s*4.3f,4,2,3,9,3,0,0,-s*.28f); box(head,"fang"+s,1,s*2.4f,2.8f,-5,1,3,1); }
                    box(head,"crest",2,0,-3.3f,1,2,4,5,-.25f,0,0);
                }
                case DRAGON -> {
                    box(r,"body",0,0,-11,1,13,12,19); box(r,"breast",1,0,-11,-6,9,9,7);
                    box(r,"neck",0,0,-17,-8,7,12,8,-.5f,0,0); head=box(r,"head",0,0,-24,-12,9,7,10);
                    box(head,"snout",1,0,1,-6,7,4,7); var tail=box(r,"tail",0,0,-10,13,7,6,12,-.12f,0,0); box(tail,"tip",2,0,-1,8,3,3,9,-.16f,0,0);
                    for(int s:new int[]{-1,1}) {
                        box(head,"horn"+s,2,s*3.3f,-4,3,2,7,2,-.65f,0,s*.2f);
                        var wing=box(r,"wing"+s,2,s*7,-16,1,3,3,11,0,0,-s*.25f);
                        box(wing,"leading",2,s*6,-2,-2,14,2,2,0,-s*.18f,-s*.20f);
                        box(wing,"sail",1,s*6,-1,3,13,1,10,0,-s*.12f,-s*.20f);
                        box(wing,"outer",1,s*15,-2.5f,2,7,1,6,0,-s*.43f,0);
                        box(wing,"finger",2,s*10,-1.5f,4,1,1.5f,11,0,-s*.45f,0);
                        for(int z:new int[]{-5,7}) box(r,"leg"+s+"_"+z,0,s*5,-4,z,4,8,4);
                    }
                }
                case NUNDU -> {
                    box(r,"body",0,0,-10,1,10,8,18); head=box(r,"head",0,0,-15,-9,9,7,8);
                    box(head,"muzzle",1,0,1,-4,6,4,4); box(head,"nose",2,0,.2f,-6,3,1.5f,1);
                    var collar=box(head,"ruff",1,0,1,3,11,8,5);
                    for(int i=0;i<12;i++) { double a=i*Math.PI/6; box(collar,"tuft"+i,2,(float)Math.sin(a)*5.5f,(float)Math.cos(a)*4.4f,0,1.6f,4,2,0,0,(float)-a); }
                    var tail=box(r,"tail",0,0,-12,13,2.4f,3,11,.35f,0,0); box(tail,"tip",2,0,-2,6,2,2,5,.65f,0,0);
                    for(int s:new int[]{-1,1}) { box(head,"ear"+s,2,s*3,-4,1,3,3,2,0,0,s*.2f);
                        for(int z:new int[]{-5,7}) { box(r,"leg"+s+"_"+z,0,s*3.5f,-5,z,3.5f,9,4); box(r,"paw"+s+"_"+z,1,s*3.5f,-1.2f,z-.7f,4,2.4f,5); } }
                }
                default -> throw new AssertionError(k);
            }
            for(int s:new int[]{-1,1}) box(head,"eye"+s,3,s*4.35f,-.7f,-2,1,1.7f,2.3f);
            return LayerDefinition.create(mesh,128,128).bakeRoot();
        }
    }
}
