package dev.mcharry.arcana.beast.marsh;


import dev.mcharry.arcana.effect.mixin.ItemEntityAccess;
import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.syncher.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.navigation.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

/** Ambush-log scavenger; it eats dropped roots, never a crop, planter or container. */
public final class Dugbog extends PathfinderMob {
    private static final Identifier ROOT = net.minecraft.resources.Identifier.fromNamespaceAndPath("arcana","mature_mandrake_root");
    private static final EntityDataAccessor<Boolean> AWAKE = SynchedEntityData.defineId(Dugbog.class, EntityDataSerializers.BOOLEAN);
    private long nextMeal, fleeUntil;
    private Vec3 threat;
    public Dugbog(EntityType<? extends Dugbog> t, Level l) {super(t,l); setPathfindingMalus(PathType.WATER,0);}
    @Override protected PathNavigation createNavigation(Level l) {return new AmphibiousPathNavigation(this,l);}
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) {super.defineSynchedData(b); b.define(AWAKE,false);}
    public boolean awake() {return entityData.get(AWAKE);}
    static boolean isRoot(ItemStack s) {return !s.isEmpty() && ROOT.equals(BuiltInRegistries.ITEM.getKey(s.getItem()));}
    private boolean offered(ItemEntity bait) {
        return bait.level()==level() && bait.isAlive() && !bait.hasPickUpDelay() && isRoot(bait.getItem())
                && ((ItemEntityAccess)bait).arcana$pickupTarget()==null && hasLineOfSight(bait);
    }
    boolean eat(ServerLevel l, ItemEntity bait) {
        if (l!=level() || !offered(bait) || distanceToSqr(bait)>2.25 || l.getGameTime()<nextMeal || l.getGameTime()<fleeUntil) return false;
        var thrower=bait.getOwner();
        var rest = bait.getItem().copy(); rest.shrink(1);
        if (rest.isEmpty()) bait.discard(); else bait.setItem(rest);
        nextMeal=l.getGameTime()+600; entityData.set(AWAKE,true); spawnAtLocation(l, MarshBeasts.BOG_BARK);
        if (thrower instanceof ServerPlayer p && p.level()==l && p.isAlive() && !p.isSpectator() && distanceToSqr(p)<=100)
            FieldLessons.complete(p,"dugbog");
        playSound(SoundEvents.FROG_EAT,.85f,.6f); l.sendParticles(ParticleTypes.COMPOSTER,getX(),getY()+.35,getZ(),6,.2,.1,.2,.02); return true;
    }
    private void retreat(ServerLevel l, Vec3 from) {
        Vec3 dest=null; double best=-Double.MAX_VALUE;
        for (var p : BlockPos.betweenClosed(blockPosition().offset(-5,-1,-5),blockPosition().offset(5,2,5))) {
            if (!l.getFluidState(p).is(FluidTags.WATER)) continue;
            var v=Vec3.atCenterOf(p); double score=v.distanceToSqr(from)-position().distanceToSqr(v)*.5;
            if (score>best) {best=score;dest=v;}
        }
        if(dest==null) dest=position().add(position().subtract(from).multiply(1,0,1).normalize().scale(4));
        getNavigation().moveTo(dest.x,dest.y,dest.z,1.25);
    }
    @Override protected void customServerAiStep(ServerLevel l) {
        super.customServerAiStep(l); if(tickCount%8!=0) return;
        if (l.getGameTime()<fleeUntil && threat!=null) {entityData.set(AWAKE,true); retreat(l,threat);return;}
        if (l.getGameTime()>=nextMeal) {
            var baits=l.getEntitiesOfClass(ItemEntity.class,getBoundingBox().inflate(8,3,8), this::offered);
            ItemEntity nearest=null; for(var b:baits) if(nearest==null || distanceToSqr(b)<distanceToSqr(nearest)) nearest=b;
            if(nearest!=null) {entityData.set(AWAKE,true);if(!eat(l,nearest)) getNavigation().moveTo(nearest,1);return;}
        }
        for(var p:l.players()) if(!p.isSpectator() && !p.isCreative() && !p.isShiftKeyDown() && distanceToSqr(p)<4 && hasLineOfSight(p)) {
            threat=p.position();fleeUntil=l.getGameTime()+48;entityData.set(AWAKE,true);retreat(l,threat);return;
        }
        entityData.set(AWAKE,false);getNavigation().stop();
    }
    @Override public boolean hurtServer(ServerLevel l, DamageSource src, float n) {
        boolean hit=super.hurtServer(l,src,n);if(hit && src.getEntity()!=null) {threat=src.getEntity().position();fleeUntil=l.getGameTime()+80;}return hit;
    }
    @Override protected void addAdditionalSaveData(ValueOutput o) {super.addAdditionalSaveData(o);o.putLong("NextRootMeal",nextMeal);}
    @Override protected void readAdditionalSaveData(ValueInput i) {super.readAdditionalSaveData(i);nextMeal=i.getLongOr("NextRootMeal",0);}
}
