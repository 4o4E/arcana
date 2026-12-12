package dev.mcharry.arcana.client.beast.trail;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.trail.*;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

public final class TrailBeastClient {
    private TrailBeastClient() {}
    private enum Shape { APE, CAT, DOG, HORSE }
    public static void init() {
        EntityRendererRegistry.register(TrailBeasts.DEMIGUISE,c->new Renderer<>(c,Shape.APE,"demiguise"));
        EntityRendererRegistry.register(TrailBeasts.KNEAZLE,c->new Renderer<>(c,Shape.CAT,"kneazle"));
        EntityRendererRegistry.register(TrailBeasts.CRUP,c->new Renderer<>(c,Shape.DOG,"crup"));
        EntityRendererRegistry.register(TrailBeasts.UNICORN,c->new Renderer<>(c,Shape.HORSE,"unicorn"));
    }
    private static final class State extends LivingEntityRenderState { int pose; boolean foal; }
    private static final class Renderer<T extends TrailBeast> extends MobRenderer<T,State,Body> {
        final Identifier coat; static final Identifier GOLD=texture("unicorn_foal");
        static Identifier texture(String id) { return Arcana.id("textures/entity/trail/"+id+".png"); }
        Renderer(EntityRendererProvider.Context c,Shape shape,String id) { super(c,new Body(shape),shape==Shape.HORSE?.6f:.28f); coat=texture(id); }
        @Override public State createRenderState() { return new State(); }
        @Override public Identifier getTextureLocation(State s) { return s.foal?GOLD:coat; }
        @Override public void extractRenderState(T mob,State s,float dt) { super.extractRenderState(mob,s,dt); s.pose=mob.isNoAi()?0:mob.trailPose(); s.foal=mob instanceof Unicorn u && u.foal(); }
    }
    private static final class Body extends EntityModel<State> {
        private final Shape shape; private final ModelPart head,tail; private final ModelPart[] legs=new ModelPart[4];
        Body(Shape s) { super(mesh(s)); shape=s; head=root().getChild("head"); tail=root().getChild("tail"); for(int i=0;i<4;i++) legs[i]=root().getChild("limb"+i); }
        // Four texture strips: coat, markings/mane, eyes, horn/muzzle.
        static PartDefinition box(PartDefinition at,String id,int strip,float x,float y,float z,float w,float h,float d,float pitch) {
            return at.addOrReplaceChild(id,CubeListBuilder.create().texOffs(0,strip*32).addBox(-w/2,0,-d/2,w,h,d),PartPose.offsetAndRotation(x,y,z,pitch,0,0));
        }
        static ModelPart mesh(Shape s) {
            var mesh=new MeshDefinition(); var root=mesh.getRoot(); boolean horse=s==Shape.HORSE,ape=s==Shape.APE,cat=s==Shape.CAT;
            float torsoY=horse?3:ape?9:17, width=horse?11:ape?8:cat?5:6, length=horse?21:ape?7:10;
            box(root,"torso",0,0,torsoY,0,width,horse?10:ape?11:5,length,0);
            float headY=horse?-4:ape?5:15,headZ=horse?-10:ape?-2:-5;
            var head=box(root,"head",0,0,headY,headZ,horse?6:ape?7:5,horse?8:ape?6:4,horse?8:5,0);
            box(head,"muzzle",ape?1:3,0,horse?4:2,horse?-4:-2.5f,horse?5:3,horse?4:2,horse?8:3,0);
            for(int i:new int[]{-1,1}) {
                box(head,"eye"+i,2,i*(horse?2.7f:ape?2:1.65f),horse?2:1,horse?-3:-2.5f,1.1f,1.1f,1,0);
                box(head,"ear"+i,1,i*(horse?2:ape?3.7f:2.4f),horse?-3:cat?-3:ape?1:0,0,cat?2.8f:1.7f,horse||cat?3.5f:ape?2:4,2,0);
            }
            if(horse) {
                box(head,"horn",3,0,-6,-1.8f,1.7f,7,1.7f,.28f); box(head,"tip",3,0,-8,-3,1,3,1,.28f);
                box(head,"mane",1,0,0,3,4,10,4,-.28f); box(root,"neck",0,0,-1,-7,6,10,7,-.25f);
            } else if(ape) for(int i=-2;i<=2;i++) box(head,"beard"+i,1,i*1.2f,4,-2.6f,1.45f,5-Math.abs(i),2,0);
            for(int i=0;i<4;i++) {
                int side=i%2==0?-1:1; boolean fore=i<2;
                float y=horse?11:ape?(fore?10:18):20;
                box(root,"limb"+i,ape&&fore?1:0,side*(width/2-(ape&&fore?-1:1)),y,(fore?-1:1)*length*.32f,horse||ape?3:2,24-y,horse?3.5f:2.3f,0);
            }
            var tail=box(root,"tail",1,0,torsoY+1,length*.49f,horse?3:ape?.5f:1.7f,horse?13:ape?.5f:cat?8:3,horse?4:1.7f,horse?.39f:cat?2.25f:1.95f);
            if(cat) box(tail,"tuft",1,0,7,0,3.3f,3.8f,3.3f,0);
            if(s==Shape.DOG) for(int i:new int[]{-1,1}) {
                tail.addOrReplaceChild("fork"+i,CubeListBuilder.create().texOffs(0,32).addBox(-.7f,0,-.7f,1.4f,4,1.4f),PartPose.offsetAndRotation(i*.5f,2,0,0,0,i*.42f));
            }
            return LayerDefinition.create(mesh,128,128).bakeRoot();
        }
        @Override public void setupAnim(State s) {
            super.setupAnim(s);
            head.yRot=s.yRot*(float)Math.PI/180f; head.xRot=s.xRot*(float)Math.PI/180f;
            for(int i=0;i<4;i++) legs[i].xRot+=Mth.cos(s.walkAnimationPos*.72f+(i==0||i==3?0:3.14159f))*s.walkAnimationSpeed*.9f;
            if(shape==Shape.CAT) { tail.xRot+=s.pose==1?.72f:0; if(s.pose==0) head.y+=1; }
            if(shape==Shape.DOG) tail.zRot+=Mth.sin(s.ageInTicks*(s.pose==1?.65f:.19f))*(s.pose==1?.42f:.16f);
            if(shape==Shape.HORSE && s.pose==3) { head.xRot+=.85f; head.y+=5; }
        }
    }
}
