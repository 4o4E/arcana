package dev.mcharry.arcana.beast.den;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.world.item.Items;
import net.minecraft.core.particles.*;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** No player search, hurt, status effect, projectiles, spawned clouds or block edits. */
public final class DenBeast extends PathfinderMob {
    public enum Stage { IDLE, WARNING, DRILL, CLEAR, TAGGED, COVER, GUARD, WIND, RESCUE, RETRIEVE, ESCAPE }
    private static final EntityDataAccessor<Integer> STAGE = SynchedEntityData.defineId(DenBeast.class,EntityDataSerializers.INT);
    public final DenBeasts.Kind kind;
    // Intentionally transient: no invitations or active drills are restored from disk.
    private ServerPlayer volunteer;
    private java.util.UUID invited;
    private long invitationDeadline;
    private Vec3 origin=Vec3.ZERO, lane=Vec3.ZERO;
    private int clock, gaze;
    private boolean tagged, invitedForChallenge, challenge;
    private int elapsed, progress;
    private static final int LIMIT=600, HOLD=20;
    DenBeast(EntityType<? extends DenBeast> type,Level level,DenBeasts.Kind kind) {
        super(type,level); this.kind=kind; setPersistenceRequired();
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(STAGE,0); }
    public Stage stage() { return Stage.values()[entityData.get(STAGE)]; }
    private void set(Stage s) { entityData.set(STAGE,s.ordinal()); clock=0; }
    private void reset() { invited=null; volunteer=null; elapsed=progress=gaze=0; challenge=tagged=false; set(Stage.IDLE); }
    private static void say(Player p,String key,Object... args) { p.sendOverlayMessage(Component.translatable("den.arcana."+key,args)); }
    private static boolean locked(LivingEntity e) { return SpellEffects.restrained(e) || SpellEffects.compelled(e); }
    @Override public void setNoAi(boolean disabled) {
        super.setNoAi(disabled);
        if(disabled && (volunteer!=null || invited!=null)) reset();
    }
    @Override public boolean isPushable() { return false; }
    @Override protected void pushEntities() {} // A training beast never shoves participants or bystanders.
    @Override protected InteractionResult mobInteract(Player p,InteractionHand hand) {
        boolean book=p.getItemInHand(hand).is(Items.BOOK);
        if(hand!=InteractionHand.MAIN_HAND || !book && !p.getItemInHand(hand).isEmpty()) return super.mobInteract(p,hand);
        if(!(p instanceof ServerPlayer sp)) return InteractionResult.SUCCESS;
        if(!isAlive() || isNoAi() || locked(this) || sp.isSpectator() || !sp.isAlive() || locked(sp)
                || sp.level()!=level() || distanceToSqr(sp)>25 || !hasLineOfSight(sp)) return InteractionResult.PASS;
        if(volunteer!=null && volunteer!=sp) { say(sp,"busy"); return InteractionResult.SUCCESS; }
        if(stage()==Stage.IDLE) {
            if(!sp.isShiftKeyDown() || book!=invitedForChallenge || !sp.getUUID().equals(invited) || level().getGameTime()>invitationDeadline) {
                invited=sp.getUUID(); invitedForChallenge=book; invitationDeadline=level().getGameTime()+200;
                say(sp,(book?"brief.":"invite.")+kind.id);
                if(book) sp.sendSystemMessage(Component.translatable("den.arcana.rules."+kind.id));
                return InteractionResult.SUCCESS;
            }
            invited=null; volunteer=sp; challenge=book; origin=position(); lane=sp.position().subtract(origin).multiply(1,0,1).normalize();
            if(lane.lengthSqr()<.5) lane=Vec3.directionFromRotation(0,getYRot());
            face(lane);
            if(challenge) {
                set(switch(kind) { case BASILISK -> Stage.COVER; case DRAGON -> Stage.GUARD; case NUNDU -> Stage.WIND; });
                hint();
            } else { set(Stage.WARNING); say(sp,"warn."+kind.id); }
        } else if(volunteer==sp) { say(sp,"cancel"); reset(); }
        return InteractionResult.SUCCESS;
    }
    private void face(Vec3 dir) { float a=(float)Math.toDegrees(Math.atan2(-dir.x,dir.z)); setYRot(a); setYHeadRot(a); setYBodyRot(a); }
    private void mark(ServerLevel level,SimpleParticleType particle,Vec3 point) {
        level.sendParticles(volunteer,particle,false,false,point.x,point.y,point.z,1,.015,.015,.015,0);
    }
    @Override protected void customServerAiStep(ServerLevel level) {
        super.customServerAiStep(level);
        if(stage()==Stage.IDLE) return;
        if(volunteer==null || !volunteer.isAlive() || volunteer.isRemoved() || volunteer.hasDisconnected() || volunteer.level()!=level || volunteer.isSpectator()
                || !isAlive() || isNoAi() || locked(this) || locked(volunteer) || position().distanceToSqr(origin)>2.25
                || volunteer.position().distanceToSqr(origin)>64 || !challenge && !hasLineOfSight(volunteer)) {
            if(volunteer!=null && !volunteer.hasDisconnected()) say(volunteer,"cancel"); reset(); return;
        }
        ++clock;
        if(stage()==Stage.TAGGED || stage()==Stage.CLEAR) { if(clock>=30) reset(); return; }
        Vec3 delta=volunteer.position().subtract(origin);
        if(kind==DenBeasts.Kind.BASILISK && delta.horizontalDistanceSqr()>.01) face(delta);
        if(challenge) { fieldTrial(level,delta); return; }
        if(stage()==Stage.WARNING) {
            if(clock%8==0) switch(kind) {
                case BASILISK -> mark(level,ParticleTypes.END_ROD,getEyePosition());
                case DRAGON -> { for(int i=1;i<=6;i++) mark(level,ParticleTypes.WAX_ON,origin.add(lane.scale(i)).add(0,.22,0)); }
                case NUNDU -> ring(level,3.5,ParticleTypes.SPORE_BLOSSOM_AIR);
            }
            if(clock>=50) { set(Stage.DRILL); say(volunteer,"drill."+kind.id); } return;
        }
        switch(kind) {
            case BASILISK -> { // A quick glance is safe; only eight uninterrupted ticks count.
                Vec3 toEyes=getEyePosition().subtract(volunteer.getEyePosition()).normalize();
                gaze=volunteer.getViewVector(1).dot(toEyes)>.86 ? gaze+1 : 0;
                if(clock%6==0) mark(level,ParticleTypes.END_ROD,getEyePosition());
                if(gaze>=8 || clock>=32) finish(gaze>=8);
            }
            case DRAGON -> { // Locked heading: the visual wave travels forward and never homes.
                double front=clock*.25, along=delta.dot(lane), side=Math.abs(delta.x*lane.z-delta.z*lane.x);
                if(clock%2==0) for(int i=-1;i<=1;i++) mark(level,ParticleTypes.SMALL_FLAME,
                        origin.add(lane.scale(front)).add(lane.z*i*.65,.52,-lane.x*i*.65));
                if(Math.abs(front-along)<=.48 && side<=.85 && Math.abs(delta.y)<1.6) tagged=true;
                if(clock>=24) finish(tagged);
            }
            case NUNDU -> { // Two grounded warning beats followed by one radial test, never poison.
                if(clock==1 || clock==12 || clock==24) ring(level,clock==24?3.5:clock/8.0+.5,ParticleTypes.HAPPY_VILLAGER);
                if(clock==24) finish(delta.horizontalDistanceSqr()<=3.5*3.5 && Math.abs(delta.y)<1.8);
            }
        }
    }
    // Course geometry is fixed at confirmation. All props, including the egg, are private
    // particle projections: nothing can be picked up by another player or left in a save.
    private Vec3 point(double forward,double side) { return origin.add(lane.scale(forward)).add(lane.z*side,0,-lane.x*side); }
    private void hint() {
        String key=switch(stage()) {
            case COVER -> "cover"; case GUARD -> "guard"; case WIND -> "wind";
            case RESCUE -> kind==DenBeasts.Kind.NUNDU?"upwind":"rescue";
            case RETRIEVE -> "retrieve"; case ESCAPE -> "escape";
            default -> throw new IllegalStateException();
        };
        say(volunteer,"goal."+key,(LIMIT-elapsed+19)/20,progress*100/HOLD);
    }
    private void advance(Stage next) { set(next); progress=gaze=0; hint(); }
    private void result(boolean success,String reason) {
        set(success?Stage.CLEAR:Stage.TAGGED);
        say(volunteer,"result."+reason);
        if(success) FieldLessons.complete(volunteer,kind.id);
    }
    private void fieldTrial(ServerLevel level,Vec3 delta) {
        if(++elapsed>LIMIT) { result(false,"timeout"); return; }
        if(elapsed%10==0) hint();
        double forward=delta.dot(lane), side=delta.x*lane.z-delta.z*lane.x;
        switch(kind) {
            case BASILISK -> {
                // Either break the eye ray with a real obstacle, or step into the shadow
                // behind the blue training screen. Looking away alone never completes cover.
                if(elapsed%5==0) {
                    for(int i=-2;i<=2;i++) for(int j=0;j<=2;j++)
                        mark(level,ParticleTypes.SOUL_FIRE_FLAME,point(1.3+i*.25,-1.5+i*.2).add(0,.25+j*.65,0));
                    mark(level,ParticleTypes.END_ROD,getEyePosition());
                }
                boolean hidden=!hasLineOfSight(volunteer) || side<=-2 && Math.abs(forward+.85*side)<1.2 && Math.abs(delta.y)<1.5;
                Vec3 eyes=getEyePosition().subtract(volunteer.getEyePosition()).normalize();
                gaze=!hidden && elapsed>40 && volunteer.getViewVector(1).dot(eyes)>.86?gaze+1:0;
                if(gaze>=12) { result(false,"gaze"); return; }
                if(stage()==Stage.COVER) {
                    progress=hidden?progress+1:0;
                    if(progress>=HOLD) advance(Stage.RESCUE);
                } else objective(level,point(2,2.3),false);
            }
            case DRAGON -> {
                int cycle=(elapsed-1)%90;
                if(cycle<50 && elapsed%5==0) for(int i=1;i<=6;i++) mark(level,ParticleTypes.WAX_ON,point(i,0).add(0,.2,0));
                if(cycle>=50 && cycle<70) {
                    double front=(cycle-49)*.3;
                    for(int i=-1;i<=1;i++) mark(level,ParticleTypes.SMALL_FLAME,point(front,i*.7).add(0,.55,0));
                    if(Math.abs(front-forward)<.6 && Math.abs(side)<.95 && Math.abs(delta.y)<1.6 && hasLineOfSight(volunteer)) {
                        result(false,"flame"); return;
                    }
                }
                if(stage()==Stage.GUARD && cycle==70) advance(Stage.RETRIEVE);
                if(stage()==Stage.ESCAPE) {
                    if(elapsed%8==0) ring(level,5.5,ParticleTypes.HAPPY_VILLAGER);
                    if(delta.horizontalDistanceSqr()>=5.5*5.5 && Math.abs(delta.y)<2) result(true,"egg");
                } else objective(level,point(2.2,0),true);
            }
            case NUNDU -> {
                // Wind blows from the beast towards the starting position. The moving
                // plume and both edges use the same fixed cone as the exposure test.
                if(elapsed%4==0) for(int i=1;i<=7;i++) {
                    double width=.65+i*.45;
                    for(int s:new int[]{-1,1}) mark(level,ParticleTypes.SPORE_BLOSSOM_AIR,point(i,width*s).add(0,.35,0));
                    mark(level,ParticleTypes.CLOUD,point(i-1+elapsed%20/20.0,0).add(0,.7,0));
                }
                boolean exposed=forward>0 && Math.abs(side)<.65+.45*forward && Math.abs(delta.y)<2 && hasLineOfSight(volunteer);
                gaze=elapsed>40 && exposed?gaze+1:0;
                if(gaze>=12) { result(false,"cloud"); return; }
                if(stage()==Stage.WIND && !exposed && Math.abs(side)>=2 && Math.abs(delta.y)<1.5) advance(Stage.RESCUE);
                if(stage()==Stage.RESCUE) objective(level,point(-2.7,0),false);
            }
        }
    }
    private void objective(ServerLevel level,Vec3 target,boolean egg) {
        if(elapsed%5==0) {
            for(int i=-3;i<=3;i++) {
                if(egg) {
                    double width=.33*Math.sqrt(1-i*i/9.0);
                    for(int s:new int[]{-1,1}) mark(level,ParticleTypes.WAX_ON,target.add(lane.z*s*width,.6+i*.15,-lane.x*s*width));
                } else {
                    mark(level,ParticleTypes.HAPPY_VILLAGER,target.add(.2*i,.3,0));
                    mark(level,ParticleTypes.HAPPY_VILLAGER,target.add(0,.3,.2*i));
                }
            }
        }
        if(stage()==Stage.GUARD) return;
        progress=volunteer.position().distanceToSqr(target)<=1 && volunteer.isShiftKeyDown()?progress+1:0;
        if(progress>=HOLD) {
            if(egg) advance(Stage.ESCAPE);
            else result(true,"saved");
        }
    }
    private void ring(ServerLevel level,double radius,SimpleParticleType particle) {
        for(int i=0;i<16;i++) { double a=i*Math.PI/8; mark(level,particle,origin.add(radius*Math.cos(a),.3,radius*Math.sin(a))); }
    }
    private void finish(boolean caught) { set(caught?Stage.TAGGED:Stage.CLEAR); say(volunteer,caught?"tagged":"clear"); }
}
