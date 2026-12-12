package dev.mcharry.arcana.beast.classroom;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.*;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.*;

/** All sessions are local, opt-in, and exclusively owned. Props represent reusable classroom equipment, never inventory to steal. */
public abstract class ClassroomMob extends PathfinderMob {
    private static final EntityDataAccessor<Integer> PHASE=SynchedEntityData.defineId(ClassroomMob.class,EntityDataSerializers.INT);
    UUID student; int elapsed; long restUntil, lessonDeadline; Vec3 origin;
    ClassroomMob(EntityType<? extends ClassroomMob> type,Level l){super(type,l);setPersistenceRequired();}
    @Override protected void defineSynchedData(SynchedEntityData.Builder b){super.defineSynchedData(b);b.define(PHASE,0);}
    public final int phase(){return entityData.get(PHASE);}
    void stage(int p){entityData.set(PHASE,p);elapsed=0;}
    boolean mine(Player p){return p.getUUID().equals(student);}
    boolean available(){return isAlive() && !isNoAi() && !SpellEffects.restrained(this) && !SpellEffects.isProxy(this);}
    public final boolean canPossessNow(){return available() && !isPassenger() && !isVehicle() && student==null && phase()==0 && (!(this instanceof Occamy) || getScale()>=.99f);}
    static boolean ready(Player p){return p.isAlive() && !p.isSpectator() && !SpellEffects.restrained(p);}
    void complete(Player p){
        if(p instanceof ServerPlayer sp && mine(p) && ready(p))
            FieldLessons.complete(sp,BuiltInRegistries.ENTITY_TYPE.getKey(getType()).getPath());
    }
    boolean start(Player p){if(!canPossessNow() || !ready(p) || level().getGameTime()<restUntil) return false;
        student=p.getUUID();origin=position();lessonDeadline=level().getGameTime()+600;stage(1);return true;}
    void finish(int rest){student=null;stage(0);origin=null;getNavigation().stop();setDeltaMovement(Vec3.ZERO);setNoGravity(false);restUntil=level().getGameTime()+rest;}
    @Override public final boolean canPickUpLoot(){return false;}
    @Override protected final InteractionResult mobInteract(Player p,InteractionHand h){
        if(!ready(p) || !available()) return InteractionResult.PASS;
        if(!(level() instanceof ServerLevel)) return InteractionResult.SUCCESS;
        if(student!=null && !mine(p)) {tell(p,"busy");return InteractionResult.SUCCESS;}
        if(student==null && level().getGameTime()<restUntil){tell(p,"rest");return InteractionResult.SUCCESS;}
        touch(p,p.getItemInHand(h));return InteractionResult.SUCCESS;
    }
    static void tell(Player p,String key){if(p instanceof ServerPlayer s)s.sendOverlayMessage(Component.translatable("hint.arcana.classroom."+key));}
    void fx(ParticleOptions type,Vec3 at,int count){((ServerLevel)level()).sendParticles(type,at.x,at.y,at.z,count,.09,.09,.09,.015);}
    void fly(Vec3 dest,double speed){getNavigation().stop();setNoGravity(true);Vec3 d=dest.subtract(position());setDeltaMovement(d.length()>speed?d.normalize().scale(speed):d);if(d.horizontalDistanceSqr()>.002)setYRot((float)Math.toDegrees(Math.atan2(-d.x,d.z)));setYBodyRot(getYRot());}
    void walk(Vec3 dest,double speed){getNavigation().moveTo(dest.x,dest.y,dest.z,speed);}
    abstract void touch(Player p,ItemStack hand);
    abstract void lesson(ServerLevel l,Player p);
    void cancel(){finish(20);}
    @Override protected final void customServerAiStep(ServerLevel l){super.customServerAiStep(l);
        if(student==null)return;
        Player p=l.getPlayerByUUID(student);
        if(!available() || p==null || !ready(p) || distanceToSqr(p)>16*16 || l.getGameTime()>lessonDeadline || ++elapsed>320){cancel();return;}
        lesson(l,p);
    }
    @Override protected void addAdditionalSaveData(ValueOutput o){super.addAdditionalSaveData(o);o.putLong("ClassRestUntil",restUntil);}
    @Override protected void readAdditionalSaveData(ValueInput i){super.readAdditionalSaveData(i);finish(0);restUntil=i.getLongOr("ClassRestUntil",0);}

    /** A teapot is a visual prop, not a placed block or inventory. A full-sized snake must navigate to it first. */
    public static final class Occamy extends ClassroomMob {
        private BlockPos pot;
        Occamy(EntityType<? extends Occamy> t,Level l){super(t,l);}
        boolean bait(Player p,BlockPos site){
            if(!level().hasChunkAt(site) || !level().getBlockState(site).isAir() || !level().getBlockState(site.below()).isCollisionShapeFullBlock(level(),site.below())
                    || Vec3.atBottomCenterOf(site).distanceToSqr(position())>49 || !start(p))return false;
            pot=site.immutable();tell(p,"pot_bait");return true;
        }
        boolean resize(float size){double w=getType().getWidth()*size*.5,h=getType().getHeight()*size;
            AABB box=new AABB(getX()-w,getY(),getZ()-w,getX()+w,getY()+h,getZ()+w);
            if(size>getScale() && (!level().noCollision(this,box) || !level().getEntities(this,box,e->e instanceof LivingEntity && e.isAlive() && !e.isSpectator()).isEmpty())) return false;
            getAttribute(Attributes.SCALE).setBaseValue(size);refreshDimensions();return true;
        }
        @Override void touch(Player p,ItemStack hand){
            if(phase()==2 && mine(p) && hand.isEmpty()){stage(3);tell(p,"pot_open");}
            else if(phase()==0 && hand.isEmpty() && getScale()<1 && resize(1))tell(p,"pot_release");
            else tell(p,phase()==2?"pot_lid":"pot_hint");
        }
        @Override void lesson(ServerLevel l,Player p){var target=Vec3.atBottomCenterOf(pot);
            if(phase()==1){if(!l.getBlockState(pot).isAir()){cancel();return;} if(elapsed%6==1){fx(ParticleTypes.HAPPY_VILLAGER,target.add(0,.2,0),3);walk(target,.9);}
                if(position().distanceToSqr(target)<.55*.55 && hasLineOfSight(p)){getNavigation().stop();resize(.38f);stage(2);playSound(SoundEvents.BUNDLE_INSERT,.7f,1.4f);tell(p,"pot_lid");}}
            else if(phase()==2){if(elapsed%18==0)fx(ParticleTypes.HAPPY_VILLAGER,position().add(0,.3,0),2);}
            else if(phase()==3 && elapsed%8==1){if(resize(getScale()<.65f?.73f:1f) && getScale()>=.99f){tell(p,"pot_release");complete(p);finish(40);}else if(elapsed%40==1)tell(p,"pot_space");}
        }
        @Override void cancel(){resize(1);pot=null;super.cancel();}
    }

    /** A cage's permanently attached practice ribbon is borrowed only during the owner's challenge. */
    public static final class Pixie extends ClassroomMob {
        Pixie(EntityType<? extends Pixie> t,Level l){super(t,l);}
        @Override void touch(Player p,ItemStack hand){
            if(hand.is(ClassroomBeasts.CAGE) && phase()==0 && start(p)){playSound(SoundEvents.ALLAY_AMBIENT_WITH_ITEM,.55f,1.5f);tell(p,"pixie_chase");}
            else if(hand.is(ClassroomBeasts.CAGE) && phase()==2 && mine(p) && p.isShiftKeyDown()){stage(3);getNavigation().stop();setDeltaMovement(Vec3.ZERO);setNoGravity(false);tell(p,"pixie_caught");complete(p);}
            else tell(p,"pixie_hint");
        }
        @Override void lesson(ServerLevel l,Player p){
            if(phase()==1){double a=elapsed*.12;fly(origin.add(Math.cos(a)*1.55,1+.28*Math.sin(a*2),Math.sin(a)*1.55),.21);
                if(elapsed%5==0)fx(ParticleTypes.NOTE,position(),1);if(elapsed>24 && p.isShiftKeyDown() && distanceToSqr(p)<25 && hasLineOfSight(p)){stage(2);tell(p,"pixie_calm");}}
            else if(phase()==2){fly(origin.add(0,.55,0),.08);if(!p.isShiftKeyDown() || elapsed>100)stage(1);}
            else if(phase()==3 && elapsed>55){fx(ParticleTypes.HAPPY_VILLAGER,position(),6);finish(60);}
            // Limit the entire orbit as well as each individual phase (standing up must not trap a pixie indefinitely).
        }
    }

    /** The reel projects a private, moving practice wisp. It never spawns or discards an ordinary projectile. */
    public static final class Swooper extends ClassroomMob {
        Vec3 wisp,velocity;
        Swooper(EntityType<? extends Swooper> t,Level l){super(t,l);}
        @Override void touch(Player p,ItemStack hand){if(phase()==0 && hand.is(ClassroomBeasts.COCOON) && start(p))tell(p,"swoop_ready");else tell(p,"swoop_hint");}
        boolean castWisp(Player p){if(phase()!=1 || !mine(p) || !available() || !ready(p))return false;
            Vec3 end=p.position().add(0,1,0),axis=p.getLookAngle(); Vec3 from=end.add(axis.scale(3.6));
            if(!clear(end,from))return false;wisp=from;velocity=axis.scale(-.085);stage(2);tell(p,"swoop_cast");return true;}
        private boolean clear(Vec3 a,Vec3 b){return level().clip(new net.minecraft.world.level.ClipContext(a,b,net.minecraft.world.level.ClipContext.Block.COLLIDER,net.minecraft.world.level.ClipContext.Fluid.NONE,this)).getType()==HitResult.Type.MISS;}
        @Override void lesson(ServerLevel l,Player p){
            if(phase()==1){fly(p.position().add(.7,.95,.15),.16);}
            else if(phase()==2){Vec3 next=wisp.add(velocity);if(elapsed>44 || !clear(wisp,next)){tell(p,"swoop_miss");stage(3);return;}
                wisp=next;fx(ParticleTypes.END_ROD,wisp,2);fly(wisp.add(0,-.2,0),.36);
                if(getBoundingBox().inflate(.22).contains(wisp) && clear(position().add(0,.2,0),wisp)){fx(ParticleTypes.ENCHANT,wisp,18);playSound(SoundEvents.AMETHYST_BLOCK_CHIME,.8f,1.4f);tell(p,"swoop_catch");complete(p);wisp=null;stage(3);}}
            else if(phase()==3){fly(p.position().add(.5,.85,0),.24);if(distanceToSqr(p)<2.5){finish(80);}}
        }
    }

    public static final class Imp extends ClassroomMob {
        Vec3 hide;
        Imp(EntityType<? extends Imp> t,Level l){super(t,l);}
        @Override void touch(Player p,ItemStack hand){
            if(phase()==0 && hand.is(ClassroomBeasts.CORD) && start(p)){Vec3 away=position().subtract(p.position()).multiply(1,0,1);
                if(away.lengthSqr()<.01)away=new Vec3(1,0,0);hide=origin.add(away.normalize().scale(3.1));tell(p,"imp_listen");}
            else if(phase()==3 && mine(p) && hand.isEmpty() && p.isShiftKeyDown()){playSound(SoundEvents.AMETHYST_BLOCK_CHIME,.6f,1.2f);fx(ParticleTypes.HAPPY_VILLAGER,position(),8);tell(p,"imp_found");complete(p);finish(100);}
            else tell(p,"imp_hint");
        }
        @Override void lesson(ServerLevel l,Player p){if(phase()==1){if(elapsed==12){playSound(SoundEvents.TRIPWIRE_CLICK_ON,.8f,1.6f);fx(ParticleTypes.NOTE,position().add(0,.7,0),3);stage(2);tell(p,"imp_flee");}}
            else if(phase()==2){if(elapsed%8==1)walk(hide,1.32);if(elapsed>60 || distanceToSqr(hide)<.7){getNavigation().stop();stage(3);}}
            else if(phase()==3 && elapsed%20==1){playSound(SoundEvents.ALLAY_AMBIENT_WITH_ITEM,.38f,.64f);fx(ParticleTypes.NOTE,position().add(0,.5,0),1);}}
    }
}
