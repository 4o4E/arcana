package dev.mcharry.arcana.client.beast.vale;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.vale.*;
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
import net.minecraft.world.entity.Entity;

public final class ValeBeastClient {
    private ValeBeastClient() {}
    public static void init() {
        EntityRendererRegistry.register(ValeBeasts.ZOUWU,c->new Draw<>(c,"zouwu",cat()));
        EntityRendererRegistry.register(ValeBeasts.RUNESPOOR,c->new Draw<>(c,"runespoor",snake()));
        EntityRendererRegistry.register(ValeBeasts.GRAPHORN,c->new Draw<>(c,"graphorn",horn()));
        var stone=new MeshDefinition(); box(stone.getRoot(),"core",0,0,-6,0,13,11,14); box(stone.getRoot(),"crest",1,0,-12,1,9,4,9);
        EntityRendererRegistry.register(ValeBeasts.BOULDER,c->new Draw<>(c,"vale_quest_boulder",stone));
    }
    private static PartDefinition box(PartDefinition p,String name,int dye,float x,float y,float z,float w,float h,float d){return p.addOrReplaceChild(name,CubeListBuilder.create().texOffs(0,32*dye).addBox(-w/2,-h/2,-d/2,w,h,d),PartPose.offset(x,y,z));}
    private static MeshDefinition cat(){
        var m=new MeshDefinition();var r=m.getRoot();box(r,"body",0,0,-12,0,12,10,21);var head=box(r,"head",1,0,-18,-10,11,10,10);
        box(head,"muzzle",2,0,2,-5,7,4,4); for(int s:new int[]{-1,1}){box(head,"ear"+s,0,s*4,-5,1,3,4,3);box(head,"eye"+s,3,s*3,-1,-5,2,2,1);box(head,"ruff"+s,1,s*6,2,1,3,8,6);}
        for(int i=0;i<4;i++)box(r,"leg"+i,0,(i%2==0?-1:1)*4,-5,(i<2?-7:7),4,10,5);
        var a=box(r,"tail",1,0,-13,12,4,5,9);var b=box(a,"curl",0,0,-2,7,4,5,9);box(b,"plume",2,0,-3,7,6,5,10);return m;
    }
    private static MeshDefinition snake(){
        var m=new MeshDefinition();var r=m.getRoot();box(r,"coil",0,0,-2,1,10,4,13);box(r,"tail",1,-2,-2,9,5,3,10);
        for(int i=0;i<3;i++){var n=box(r,"neck"+i,i%2,(i-1)*4,-6,-4,3,8,3);var h=box(n,"head",i==1?1:0,0,-4,-1,4,3,6);box(h,"eye",3,0,-1,-3,3,1,1);box(h,"tongue",2,0,1,-4,1,1,3);} return m;
    }
    private static MeshDefinition horn(){
        var m=new MeshDefinition();var r=m.getRoot();box(r,"body",0,0,-14,1,17,15,24);box(r,"hump",1,0,-21,-3,16,8,13);
        var h=box(r,"head",0,0,-15,-14,12,12,11);for(int s:new int[]{-1,1}){var base=box(h,"horn"+s,2,s*4,-6,-3,4,9,4);box(base,"tip",2,0,-5,-1,2,4,3);box(h,"eye"+s,3,s*5,-2,-5,2,2,2);box(h,"barbel"+s,1,s*3,5,-6,2,7,2);}
        for(int i=0;i<4;i++)box(r,"leg"+i,1,(i%2==0?-1:1)*6,-6,(i<2?-7:8),6,12,7);box(r,"tail",1,0,-13,15,4,5,9);return m;
    }
    static final class State extends EntityRenderState {float yaw, stride;int phase;boolean visible;}
    private static final class Draw<T extends Entity> extends EntityRenderer<T,State>{
        final Skin skin;final Identifier texture;
        Draw(EntityRendererProvider.Context c,String id,MeshDefinition mesh){super(c);texture=Arcana.id("textures/entity/"+id+".png");skin=new Skin(id,LayerDefinition.create(mesh,128,128).bakeRoot());}
        @Override public State createRenderState(){return new State();}
        @Override public void extractRenderState(T e,State s,float partial){super.extractRenderState(e,s,partial);s.yaw=e.getYRot(partial);s.visible=!e.isInvisible();s.phase=e instanceof ValeBeast b?b.posture():0;s.stride=(float)Math.min(1,e.position().subtract(e.oldPosition()).horizontalDistance()*8);}
        @Override public void submit(State s,PoseStack p,SubmitNodeCollector c,CameraRenderState cam){if(s.visible){p.pushPose();p.rotateDegrees(Axis.YP,180-s.yaw);p.scale(-1,-1,1);c.submitModel(skin,s,p,RenderTypes.entitySolid(texture),s.lightCoords,OverlayTexture.NO_OVERLAY,-1,null,s.outlineColor);p.popPose();}super.submit(s,p,c,cam);}
    }
    private static final class Skin extends Model<State>{
        final String id; Skin(String id,ModelPart root){super(root,RenderTypes::entitySolid);this.id=id;}
        @Override public void setupAnim(State s){super.setupAnim(s);float t=s.ageInTicks;
            if(id.equals("vale_quest_boulder"))return;
            var tail=root().getChild("tail");tail.yRot=.22f*(float)Math.sin(t*.16);
            if(id.equals("runespoor")){for(int i=0;i<3;i++){var n=root().getChild("neck"+i);boolean active=s.phase==i;n.zRot=(1-i)*.22f;n.xRot=active?-.22f:.22f;n.yRot=(float)Math.sin(t*(active?.19:.06)+i)*(active?.44f:.12f);n.getChild("head").y-=active?1:0;}return;}
            for(int i=0;i<4;i++)root().getChild("leg"+i).xRot=.44f*s.stride*(float)Math.sin(t*.55+(i==0||i==3?0:Math.PI));
            var head=root().getChild("head");head.xRot=s.phase==2?.29f:s.phase==1?.12f:0;
            if(id.equals("zouwu")){tail.xRot=s.phase==3?-.22f:.18f;tail.getChild("curl").xRot=.46f;tail.getChild("curl").yRot=.33f*(float)Math.sin(t*.17-.6);}
            else {for(int side:new int[]{-1,1}){var horn=head.getChild("horn"+side);horn.xRot=.45f;horn.zRot=side*.20f;}head.y+=(float)Math.sin(t*.10)*.35f;}
        }
    }
}
