package dev.mcharry.arcana.beast.reserve;

import dev.mcharry.arcana.beast.reserve.ReserveBeasts.Kind;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.*;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.*;

/** Opt-in reserve encounters. No attack-target selector, area damage, explosions, fire placement or generated reinforcements. */
public final class ReserveBeast extends PathfinderMob {
    public enum Phase { IDLE, WARN, ACTION, REST }
    private static final EntityDataAccessor<Integer> STAGE = SynchedEntityData.defineId(ReserveBeast.class,EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> ARMORED = SynchedEntityData.defineId(ReserveBeast.class,EntityDataSerializers.BOOLEAN);
    private static final int LEASH = 8;
    public final Kind kind;
    private Player volunteer;
    private ReserveBeast leader;
    private Vec3 origin, direction = new Vec3(0,0,1);
    private int clock, age, feeds;
    private boolean struck, lit;
    ReserveBeast(EntityType<? extends ReserveBeast> type, Level world, Kind kind) {
        super(type,world); this.kind = kind; setPersistenceRequired();
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) {
        super.defineSynchedData(b); b.define(STAGE,0); b.define(ARMORED,false);
    }
    public Phase phase() { return Phase.values()[entityData.get(STAGE)]; }
    public boolean armored() { return entityData.get(ARMORED); }
    private void phase(Phase p) { entityData.set(STAGE,p.ordinal()); clock=0; }
    private void rest() { phase(Phase.REST); volunteer=null; leader=null; getNavigation().stop(); }
    private static boolean free(LivingEntity e) {
        return e.isAlive() && !e.isRemoved() && !SpellEffects.compelled(e) && !SpellEffects.actionsLocked(e);
    }
    public boolean canPossessNow() { return phase()==Phase.IDLE && !isNoAi() && free(this); }
    @Override public boolean isPushable() { return false; }
    @Override protected void pushEntities() {} // Charges never push anyone out of the way.
    @Override public void setNoAi(boolean disabled) {
        super.setNoAi(disabled);
        // A frozen mob no longer receives customServerAiStep. Never resume a stale charge.
        if(disabled && volunteer!=null) rest();
    }
    private void say(Player p,String key) { p.sendOverlayMessage(Component.translatable("reserve.arcana." + key)); }
    private boolean active() {
        return volunteer!=null && !isNoAi() && free(this) && free(volunteer) && !volunteer.isSpectator()
                && volunteer.level()==level() && !(volunteer instanceof ServerPlayer sp && sp.hasDisconnected())
                && position().distanceToSqr(origin)<=LEASH*LEASH && volunteer.position().distanceToSqr(origin)<=LEASH*LEASH
                && (leader==null || leader.volunteer==volunteer && leader.active());
    }
    private void finish(boolean objective) {
        Player p=volunteer;
        boolean passed=objective && !struck && leader==null && active();
        rest();
        if(passed && p instanceof ServerPlayer sp) FieldLessons.complete(sp,BuiltInRegistries.ENTITY_TYPE.getKey(getType()).getPath());
        if(p!=null) say(p,passed ? kind==Kind.ACROMANTULA?"parley":"success" : struck?"tagged":"miss");
    }
    private void parley() {
        var chief=leader==null?this:leader;
        if(active()) chief.finish(true);
        if(leader!=null) rest();
    }
    @Override protected InteractionResult mobInteract(Player p, InteractionHand hand) {
        var stack=p.getItemInHand(hand);
        boolean food=kind==Kind.BLAST_ENDED_SKEWT && stack.is(Items.SLIME_BALL) && !armored();
        boolean silk=kind==Kind.ACROMANTULA && stack.is(Items.STRING);
        if (!food && !silk && !stack.isEmpty()) return super.mobInteract(p,hand);
        if (level() instanceof ServerLevel && free(p) && !p.isSpectator() && free(this) && !isNoAi()
                && p.level()==level() && distanceToSqr(p)<=36 && hasLineOfSight(p)) {
            if (volunteer!=null) {
                if(p!=volunteer) say(p,"busy");
                else if(silk) parley();
                else if(stack.isEmpty()) {
                    if(leader!=null) leader.rest();
                    rest(); say(p,"cancel");
                }
            } else if(phase()!=Phase.IDLE) say(p,"rest");
            else if (food) { stack.consume(1,p); feeds++; if (feeds>=3) mature(); say(p,armored()?"mature":"fed"); }
            else if (silk) say(p,"start");
            else if(hand==InteractionHand.MAIN_HAND) {
                begin(p,null); say(p,switch(kind) { case ACROMANTULA -> "spider"; case FIRE_CRAB -> "crab"; case ERUMPENT -> "horn"; default -> "tail"; });
            }
        }
        return InteractionResult.SUCCESS;
    }
    private void begin(Player p, ReserveBeast chief) {
        volunteer=p; leader=chief; origin=position(); direction=p.position().subtract(position()).multiply(1,0,1).normalize();
        if(direction.lengthSqr()<.5) direction=Vec3.directionFromRotation(0,getYRot());
        struck=lit=false; phase(Phase.WARN); getNavigation().stop();
        playSound(switch(kind){case ACROMANTULA -> SoundEvents.SPIDER_AMBIENT; case FIRE_CRAB -> SoundEvents.FIRE_EXTINGUISH; default -> SoundEvents.RAVAGER_STEP;},.6f,.85f);
    }
    private void mature() {
        entityData.set(ARMORED,true); age=1200; getAttribute(Attributes.SCALE).setBaseValue(1.0);
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out); out.putInt("ReserveAge",age); out.putInt("ReserveFeeds",feeds); out.putBoolean("ReserveArmor",armored());
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in); age=Mth.clamp(in.getIntOr("ReserveAge",0),0,1200); feeds=Mth.clamp(in.getIntOr("ReserveFeeds",0),0,3);
        if(kind==Kind.BLAST_ENDED_SKEWT && in.getBooleanOr("ReserveArmor",false)) mature();
        // No player or active encounter may survive a reload.
    }
    @Override protected void customServerAiStep(ServerLevel world) {
        super.customServerAiStep(world);
        if (kind==Kind.BLAST_ENDED_SKEWT && !armored()) {
            if (++age>=1200) mature(); else if(age==1 || getAttribute(Attributes.SCALE).getBaseValue()!=.64) getAttribute(Attributes.SCALE).setBaseValue(.64);
        }
        ++clock;
        if (phase()==Phase.REST) { if(clock>=46) phase(Phase.IDLE); return; }
        if (phase()==Phase.IDLE) {
            if (kind==Kind.BLAST_ENDED_SKEWT && !armored() && tickCount%32==0 && onGround()) {
                // Short alternating hops, not pathfinding towards players.
                float angle=getYRot()+(tickCount%64==0?146:-152); turn(angle); Vec3 hop=Vec3.directionFromRotation(0,angle).scale(.15); setDeltaMovement(hop.x,.16,hop.z);
            }
            return;
        }
        if(!active()) { rest(); return; }
        if(kind==Kind.ACROMANTULA && (volunteer.isShiftKeyDown() || volunteer.getMainHandItem().is(Items.STRING))) { parley(); return; }
        if(phase()==Phase.WARN) {
            float yaw=(float)Math.toDegrees(Math.atan2(-direction.x,direction.z)) + (kind==Kind.FIRE_CRAB?180:0);
            turn(Mth.approachDegrees(getYRot(),yaw,kind==Kind.FIRE_CRAB?9:16));
            if(clock%4==0) {
                Vec3 mark=position().add(direction.scale(kind==Kind.BLAST_ENDED_SKEWT?-.48:.48)).add(0,getBbHeight()*.62,0);
                puff(world,kind==Kind.FIRE_CRAB?ParticleTypes.SMOKE:kind==Kind.ACROMANTULA?ParticleTypes.CRIT:ParticleTypes.ELECTRIC_SPARK,mark,3);
            }
            if(clock >= (kind==Kind.FIRE_CRAB ? 34 : kind==Kind.ACROMANTULA ? 40 : 28)) {
                if(kind==Kind.ACROMANTULA && leader==null) {
                    // Only recruit two pre-existing, idle neighbours; followers never recruit.
                    world.getEntitiesOfClass(ReserveBeast.class,getBoundingBox().inflate(4),b->b!=this && b.kind==kind && b.canPossessNow() && b.hasLineOfSight(volunteer))
                        .stream().limit(2).forEach(b -> b.begin(volunteer,this));
                }
                // Keep the jet's centre below the top of the one-block beacon even at its apex.
                if(kind==Kind.BLAST_ENDED_SKEWT && onGround()) setDeltaMovement(0,armored()?.16:.12,0);
                playSound(kind==Kind.FIRE_CRAB?SoundEvents.BLAZE_SHOOT:kind==Kind.ACROMANTULA?SoundEvents.SPIDER_STEP:SoundEvents.RAVAGER_STEP,.75f,1.0f);
                phase(Phase.ACTION);
            }
            return;
        }
        switch(kind) {
            case FIRE_CRAB -> flame(world);
            case ACROMANTULA -> web(world);
            default -> rush(world);
        }
    }
    private void turn(float yaw) { setYRot(yaw); setYBodyRot(yaw); setYHeadRot(yaw); }
    private void web(ServerLevel w) {
        if(clock<=6) {
            Vec3 a=position().add(0,getBbHeight()*.60,0), b=firstHit(w,a,3.6).getLocation();
            for(double d=.3;d<a.distanceTo(b);d+=.55) puff(w,ParticleTypes.CRIT,a.add(direction.scale(d)),1);
            if(!struck && canTouch(a,b,.32)) {
                if(!volunteer.isCreative()) volunteer.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,36,0));
                struck=true;
                if(leader!=null) leader.struck=true;
            }
        }
        // The chief remains active until the small guard wave finishes or the player calls it off.
        if(leader==null && clock>=58) finish(false);
        else if(leader!=null && clock>=8) rest();
    }
    private void flame(ServerLevel w) {
        Vec3 start=position().add(0,getBbHeight()*.58,0); var hit=firstHit(w,start,3.6); Vec3 end=hit.getLocation();
        if(clock%2==1) for(double d=.4;d<start.distanceTo(end);d+=.36) puff(w,ParticleTypes.SMALL_FLAME,start.add(direction.scale(d)),2);
        if(!lit && hit.getType()==HitResult.Type.BLOCK) lit=light(w,hit.getBlockPos());
        if(canTouch(start,end,.28)) struck=true; // Score contact, never deal damage or set fire.
        if(clock>=8) finish(lit);
    }
    private boolean light(ServerLevel w,BlockPos pos) {
        var s=w.getBlockState(pos);
        return s.is(ReserveBeasts.BEACON) && !s.getValue(BlockStateProperties.LIT)
                && w.setBlockAndUpdate(pos,s.setValue(BlockStateProperties.LIT,true));
    }
    private void rush(ServerLevel w) {
        boolean horn=kind==Kind.ERUMPENT;
        double speed=horn?.48:armored()?.52:.35;
        Vec3 start=position().add(0,Math.min(.5,getBbHeight()*.5),0);
        var front=firstHit(w,start,getBbWidth()*.5+speed);
        if(front.getType()==HitResult.Type.BLOCK) {
            var pos=front.getBlockPos();
            boolean target=horn ? w.getBlockState(pos).is(ReserveBeasts.CRAG) && w.removeBlock(pos,false) : light(w,pos);
            puff(w,ParticleTypes.POOF,front.getLocation(),7); finish(target); return;
        }
        if(!w.hasChunkAt(BlockPos.containing(position().add(direction.scale(speed))))) { rest(); return; }
        move(MoverType.SELF,direction.scale(speed));
        puff(w,ParticleTypes.CLOUD,position().subtract(direction.scale(.5)).add(0,.23,0),2);
        if(volunteer.getBoundingBox().intersects(getBoundingBox()) && hasLineOfSight(volunteer)) struck=true;
        if(horizontalCollision || clock >= (horn?12:10)) finish(false);
    }
    private BlockHitResult firstHit(ServerLevel w,Vec3 start,double len) {
        return w.clip(new ClipContext(start,start.add(direction.scale(len)),ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,this));
    }
    private boolean canTouch(Vec3 a,Vec3 b,double radius) {
        AABB target=volunteer.getBoundingBox().inflate(radius);
        return hasLineOfSight(volunteer) && (target.contains(a)||target.clip(a,b).isPresent());
    }
    private void puff(ServerLevel w,SimpleParticleType type,Vec3 p,int count) { w.sendParticles(type,p.x,p.y,p.z,count,.045,.04,.045,.009); }
}
