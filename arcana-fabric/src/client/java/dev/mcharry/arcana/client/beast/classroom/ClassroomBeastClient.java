package dev.mcharry.arcana.client.beast.classroom;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.classroom.*;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.*;
import net.minecraft.client.model.geom.builders.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;

/** Four separately baked silhouettes. Texture strips represent skin, wings, eye/beak, and the attached teaching prop. */
public final class ClassroomBeastClient {
    private ClassroomBeastClient() {}
    public static void init(){
        EntityRendererRegistry.register(ClassroomBeasts.OCCAMY,c->new Renderer<>(c,0,"occamy"));
        EntityRendererRegistry.register(ClassroomBeasts.CORNISH_PIXIE,c->new Renderer<>(c,1,"cornish_pixie"));
        EntityRendererRegistry.register(ClassroomBeasts.SWOOPING_EVIL,c->new Renderer<>(c,2,"swooping_evil"));
        EntityRendererRegistry.register(ClassroomBeasts.IMP,c->new Renderer<>(c,3,"imp"));
    }
    static final class State extends LivingEntityRenderState { int phase; }
    static final class Renderer<T extends ClassroomMob> extends MobRenderer<T,State,Shape> {
        private final Identifier skin;
        Renderer(EntityRendererProvider.Context c,int kind,String id){super(c,new Shape(kind),kind==0?.46f:.22f);skin=Arcana.id("textures/entity/classroom/"+id+".png");}
        @Override public State createRenderState(){return new State();}
        @Override public Identifier getTextureLocation(State s){return skin;}
        @Override public void extractRenderState(T mob,State state,float delta){super.extractRenderState(mob,state,delta);state.phase=mob.phase();}
    }
    static final class Shape extends EntityModel<State> {
        final int k; final ModelPart left,right,prop;
        Shape(int kind){super(bake(kind));k=kind;left=root().getChild("left");right=root().getChild("right");prop=root().getChild("prop");}
        static PartDefinition part(PartDefinition p,String name,int material,float x,float y,float z,float w,float h,float d,float ox,float oy,float oz,float rx,float ry,float rz){
            return p.addOrReplaceChild(name,CubeListBuilder.create().texOffs(0,material*16).addBox(x,y,z,w,h,d),PartPose.offsetAndRotation(ox,oy,oz,rx,ry,rz));}
        static void box(PartDefinition p,String n,int mat,float x,float y,float z,float w,float h,float d){part(p,n,mat,x,y,z,w,h,d,0,0,0,0,0,0);}
        static ModelPart bake(int k){var mesh=new MeshDefinition();var r=mesh.getRoot();
            if(k==0){ // coiled feathered serpent: a low segmented spiral, raised neck, crested beak and plumed wings
                for(int i=0;i<11;i++){double a=.5+i*.52;float g=2.9f-i*.13f;
                    part(r,"coil"+i,0,-g/2,-g/2,-2.2f,g,g,4.4f,(float)Math.cos(a)*(4.7f-i*.15f),22-i*.18f,(float)Math.sin(a)*4.2f,0,(float)-a,0);}
                part(r,"neck",0,-1.55f,-6,-1.6f,3.1f,7,3.2f,2.8f,20.7f,-1.8f,.34f,0,-.14f);
                box(r,"head",0,-.1f,12.8f,-6.9f,4.6f,3.6f,5);box(r,"bill",2,.55f,14.4f,-9.6f,3.25f,1.55f,3.1f);
                for(int i=0;i<3;i++)part(r,"crest"+i,1,-.45f,-2.8f,0,.9f,3.5f,1.1f,.65f+i*1.1f,13,-3.9f,-.55f,0,(i-1)*.21f);
            }else if(k==1 || k==3){ // pixie is upright and blue; imp has a hunched back, hanging arms, curled tail, no wings
                float dy=k==1?1.6f:0;box(r,"body",0,-1.65f,17+dy,-1.22f,3.3f,4.1f,2.55f);
                box(r,"head",0,-2.45f,12+dy,-2.2f,4.9f,4.8f,3.8f);
                for(int s:new int[]{-1,1}){part(r,"ear"+s,1,-.6f,-2.7f,-.55f,1.2f,3.1f,1.1f,s*2.35f,14+dy,-.5f,.1f,0,s*.71f);
                    box(r,"eye"+s,2,s*1.25f-.45f,13.8f+dy,-2.42f,.9f,1,.4f);
                    if(k==1)part(r,"arm"+s,0,-.55f,0,-.55f,1.1f,3.8f,1.1f,s*1.8f,17.3f+dy,0,-.47f,0,-s*.36f);
                    part(r,"leg"+s,0,-.7f,0,-.75f,1.4f,3.35f-dy*.55f,1.5f,s*1.05f,20.55f+dy*.55f,0,-.14f,0,-s*.19f);}
                if(k==3){part(r,"tail",1,-.58f,-.6f,0,1.16f,1.2f,4.6f,0,20.6f,.6f,.55f,0,0);box(r,"nose",1,-1.1f,15.4f,-3.5f,2.2f,1.2f,1.8f);}
            }else{ // triangular mantle, skull mask and broad stepped butterfly wings
                box(r,"thorax",0,-2.4f,17.8f,-2,4.8f,3.7f,5.5f);box(r,"skull",2,-1.9f,16.9f,-4.3f,3.8f,3,3.3f);
                for(int s:new int[]{-1,1})box(r,"socket"+s,0,s*1.04f-.38f,17.6f,-4.43f,.82f,.8f,.3f);}
            for(int s:new int[]{-1,1}){String name=s<0?"left":"right";
                if(k==3){part(r,name,0,-.72f,0,-.72f,1.45f,4.9f,1.45f,s*2,17.3f,-.05f,-.22f,0,-s*.32f);continue;}
                float len=k==2?9:k==1?4.1f:6.2f,depth=k==2?6.1f:k==1?2.3f:3.8f;
                var wing=part(r,name,1,s<0?-len:0,-.42f,-depth*.5f,len,.84f,depth,s*(k==0?2:1.55f),k==2?19.1f:k==1?18.3f:17.4f,k==0?-1:1,.10f,s*.27f,-s*.25f);
                part(wing,"tip",1,s<0?-len*.55f:0,-.34f,-.8f,len*.55f,.68f,depth*.7f,s*len*.84f,0,0,0,-s*.36f,0);
                part(wing,"lobe",k==2?3:1,s<0?-len*.65f:0,-.3f,0,len*.65f,.6f,depth*.72f,s*len*.17f,0,depth*.35f,0,-s*.15f,0);}
            var prop=r.addOrReplaceChild("prop",CubeListBuilder.create(),PartPose.ZERO);
            if(k==0){box(prop,"cup",3,-6.5f,18,-6,13,6,12);box(prop,"rim",2,-6.7f,17.5f,-6.2f,13.4f,1,12.4f);
                part(prop,"spout",3,-1.4f,-3,-1.1f,2.8f,5,2.2f,-7,18,0,0,0,-.64f);box(prop,"handle",3,6.1f,18,-.75f,3.2f,4,1.5f);}
            if(k==1){box(prop,"ribbon",3,2.8f,19,-2.6f,1,4.8f,.65f);box(prop,"bow",3,1.6f,19,-2.4f,3.6f,1.2f,1.1f);
                var cage=r.addOrReplaceChild("cage",CubeListBuilder.create(),PartPose.ZERO);box(cage,"base",3,-4,23,-4,8,1,8);box(cage,"top",3,-4,12,-4,8,1,8);
                for(int x:new int[]{-4,3})for(int z:new int[]{-4,3})box(cage,"bar"+x+"_"+z,2,x,13,z,.6f,10,.6f);}
            if(k==2)box(prop,"fold",1,-2.7f,17.2f,-2.4f,5.4f,5.7f,5.6f);
            if(k==3){box(prop,"cord",3,2.2f,20,-1.7f,.8f,2.6f,.8f);box(prop,"bell",2,1.6f,22,-2.3f,2,1.2f,2);}
            return LayerDefinition.create(mesh,64,64).bakeRoot();}
        @Override public void setupAnim(State s){super.setupAnim(s);float wave=(float)Math.sin(s.ageInTicks*(k==1?.62:.28));
            if(k==3){left.xRot+=wave*(s.phase==2?.75f:.12f);right.xRot-=wave*(s.phase==2?.75f:.12f);}
            else{float beat=s.phase==2 && k==1?.08f:k==0?.16f:.50f;left.zRot+=beat*wave;right.zRot-=beat*wave;}
            prop.visible=switch(k){case 0->s.phase==2;case 1->s.phase==1 || s.phase==2;case 2->s.phase!=2 && s.phase!=3;default->s.phase!=0;};
            if(k==1)root().getChild("cage").visible=s.phase==3;
            if(k==2)left.visible=right.visible=!prop.visible;
        }
    }
}
