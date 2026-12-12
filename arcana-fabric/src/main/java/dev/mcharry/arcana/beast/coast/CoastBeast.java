package dev.mcharry.arcana.beast.coast;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;
import java.util.function.Predicate;

/** All timers advance in active mob AI only. Never edits terrain, hives, dropped items or inventories other than the interacting hand. */
public final class CoastBeast extends PathfinderMob {
    private static final EntityDataAccessor<Integer> SIGNAL = SynchedEntityData.defineId(CoastBeast.class, EntityDataSerializers.INT);
    public final CoastBeasts.Kind kind;
    private BlockPos den, bait, hive, flower;
    private boolean recovered, dressed, pollen;
    private int alarm, bearing, observed, stingDelay, syrup, rest, phase;

    CoastBeast(EntityType<? extends CoastBeast> type, Level level, CoastBeasts.Kind kind) {
        super(type,level); this.kind=kind;
        if (kind == CoastBeasts.Kind.BILLYWIG || kind == CoastBeasts.Kind.GLUMBUMBLE) setNoGravity(true);
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(SIGNAL,0); }
    public int signal() { return entityData.get(SIGNAL); }
    private void signal(int n) { entityData.set(SIGNAL,n); }
    public boolean canPossessNow() { return free() && !isPassenger() && !isVehicle() && observed==0 && bait==null && !(recovered && !dressed); }
    private void complete(Player p) {
        if (p instanceof ServerPlayer sp) FieldLessons.complete(sp,BuiltInRegistries.ENTITY_TYPE.getKey(getType()).getPath());
    }
    private boolean free() { return isAlive() && !isNoAi() && !SpellEffects.restrained(this) && !SpellEffects.isProxy(this); }
    private static void hint(Player p, String key) { if (p instanceof ServerPlayer s) s.sendOverlayMessage(Component.translatable("arcana.coast."+key)); }
    private void puff(ServerLevel l) { l.sendParticles(ParticleTypes.HAPPY_VILLAGER,getX(),getY()+getBbHeight(),getZ(),4,.12,.08,.12,.01); }
    private boolean near(Vec3 v,double d) { return position().distanceToSqr(v)<d*d; }
    private void fly(Vec3 v,double speed) {
        Vec3 diff=v.subtract(position()); if(diff.length()>speed) diff=diff.normalize().scale(speed);
        setDeltaMovement(diff); if(diff.horizontalDistanceSqr()>.0005) setYRot((float)Math.toDegrees(Math.atan2(-diff.x,diff.z)));
    }
    private void walk(BlockPos p) { getNavigation().moveTo(p.getX()+.5,p.getY(),p.getZ()+.5,1); }
    private BlockPos closest(ServerLevel l, BlockPos center, int r, Predicate<BlockState> filter) {
        BlockPos best=null; double distance=Double.MAX_VALUE;
        for(BlockPos p:BlockPos.betweenClosed(center.offset(-r,-2,-r),center.offset(r,3,r))) {
            double d=p.distSqr(center); if(d<distance && l.hasChunkAt(p) && filter.test(l.getBlockState(p))) { best=p.immutable(); distance=d; }
        }
        return best;
    }
    @Override protected void customServerAiStep(ServerLevel l) {
        super.customServerAiStep(l); if(!free()) return;
        // Re-anchor after transport/teleport; never navigate back across unloaded terrain.
        if(den==null || den.distSqr(blockPosition())>24*24 || !l.hasChunkAt(den)) den=blockPosition();
        if(bait!=null && (bait.distSqr(blockPosition())>16*16 || !l.hasChunkAt(bait))) bait=null;
        phase++;
        switch(kind) {
            case MURTLAP -> rat(l);
            case CLABBERT -> frog(l);
            case BILLYWIG -> bug(l);
            case GLUMBUMBLE -> bee(l);
        }
    }
    private void rat(ServerLevel l) {
        if(phase%10!=1) return;
        Player near=l.getNearestPlayer(this,3);
        if(near!=null && (!near.isShiftKeyDown() || bait!=null)) { walk(den); signal(1); return; }
        if(bait!=null) {
            // Feeding is voluntary: no world item can be taken, and a crowded station is never used.
            if(l.getNearestPlayer(bait.getX()+.5,bait.getY(),bait.getZ()+.5,3,false)!=null) return;
            signal(2); walk(bait);
            if(near(Vec3.atBottomCenterOf(bait),1.45)) { bait=null; recovered=true; heal(4); puff(l); signal(0); }
        } else if(phase%80==1) {
            var water=closest(l,den,3,s -> s.getFluidState().is(FluidTags.WATER));
            // Local tidal cycle, read-only; never moves water or forces a chunk to load.
            if(water!=null && (l.getGameTime()/600)%2==0) {
                for(Direction dir:Direction.Plane.HORIZONTAL) {
                    var shore=water.relative(dir); if(!l.hasChunkAt(shore)) continue;
                    if(l.getBlockState(shore).isAir() && l.getBlockState(shore.below()).isSolidRender()) { walk(shore); break; }
                }
            } else walk(den);
            signal(0);
        }
    }
    private void frog(ServerLevel l) {
        if(alarm>0) { alarm--; signal(alarm); }
        if(phase%10!=1) return;
        var enemies=l.getEntitiesOfClass(Monster.class,getBoundingBox().inflate(7), e -> e.isAlive() && distanceToSqr(e)<=49 && hasLineOfSight(e));
        if(enemies.isEmpty()) return;
        var e=enemies.stream().min(java.util.Comparator.comparingDouble(this::distanceToSqr)).orElseThrow();
        Vec3 delta=e.position().subtract(position()); bearing=Math.abs(delta.x)>Math.abs(delta.z)?(delta.x>0?1:3):(delta.z>0?2:0);
        alarm=40; signal(alarm);
        if(onGround()) {
            BlockPos branch=closest(l,blockPosition().above(),3,s -> s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS));
            if(branch!=null && branch.getY()>=getBlockY() && l.getBlockState(branch.above()).isAir()) {
                var aim=Vec3.atBottomCenterOf(branch.above()).subtract(position()).normalize();
                setDeltaMovement(aim.x*.32,.54,aim.z*.32);
            }
        }
    }
    private void bug(ServerLevel l) {
        if(stingDelay>0) stingDelay--;
        if(observed>0) { observed--; signal(observed>0?1:0); setDeltaMovement(Vec3.ZERO); return; }
        Player p=l.getNearestPlayer(this,5);
        Vec3 center=p!=null&&!p.isSpectator()?p.position().add(0,1.15,0):Vec3.atBottomCenterOf(den).add(0,.8,0);
        double a=phase*.085+getId(); fly(center.add(Math.cos(a)*1.45,.24*Math.sin(2*a),Math.sin(a)*1.45),.15);
    }
    @Override public boolean hurtServer(ServerLevel l,DamageSource source,float amount) {
        boolean hit=super.hurtServer(l,source,amount);
        if(hit && free() && kind==CoastBeasts.Kind.BILLYWIG && observed==0 && stingDelay==0 && source.getDirectEntity() instanceof Player p && !p.isSpectator() && !SpellEffects.compelled(p) && !SpellEffects.actionsLocked(p) && distanceToSqr(p)<16) {
            stingDelay=120; p.addEffect(new MobEffectInstance(MobEffects.LEVITATION,22,0)); p.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING,120,0)); hint(p,"sting");
        }
        return hit;
    }
    private static boolean nest(BlockState s) { return s.is(Blocks.BEE_NEST)||s.is(Blocks.BEEHIVE); }
    private void bee(ServerLevel l) {
        if(rest>0) {rest--; setDeltaMovement(Vec3.ZERO); return;}
        if(phase%20==1) {
            if(hive==null || !l.hasChunkAt(hive) || !nest(l.getBlockState(hive))) { hive=closest(l,blockPosition(),4,CoastBeast::nest); pollen=false; syrup=0; }
            if(hive!=null && (flower==null || !l.hasChunkAt(flower) || !l.getBlockState(flower).is(BlockTags.FLOWERS))) flower=closest(l,hive,4,s->s.is(BlockTags.FLOWERS));
        }
        if(hive==null || flower==null || !l.hasChunkAt(hive) || !l.hasChunkAt(flower) || !nest(l.getBlockState(hive)) || !l.getBlockState(flower).is(BlockTags.FLOWERS)) {pollen=false;signal(0);setDeltaMovement(Vec3.ZERO);return;}
        var v=Vec3.atCenterOf(pollen?hive:flower).add(0,.82,0); fly(v,.12);
        if(near(v,.85)) {
            if(pollen) { syrup=Math.min(4,syrup+1); rest=80; } else rest=20;
            pollen=!pollen; setDeltaMovement(Vec3.ZERO);
        }
        signal(pollen?1:0);
    }
    @Override protected InteractionResult mobInteract(Player p,InteractionHand hand) {
        if(!free() || !p.isAlive() || p.isSpectator() || SpellEffects.restrained(p)) return InteractionResult.PASS;
        var stack=p.getItemInHand(hand);
        if(!(level() instanceof ServerLevel l)) return super.mobInteract(p,hand);
        switch(kind) {
            case MURTLAP -> {
                if(stack.is(Items.COD) && !recovered && bait==null) { bait=blockPosition(); stack.consume(1,p); hint(p,"bait"); return InteractionResult.SUCCESS; }
                if(stack.isEmpty() && recovered && !dressed) { dressed=true; p.setItemInHand(hand,CoastBeasts.CARE_DRESSING.getDefaultInstance()); hint(p,"care"); complete(p); return InteractionResult.SUCCESS; }
            }
            case CLABBERT -> {
                if(stack.isEmpty()) { hint(p,alarm==0?"clear":switch(bearing){case 1->"east";case 2->"south";case 3->"west";default->"north";}); if(alarm>0) complete(p); return InteractionResult.SUCCESS; }
            }
            case BILLYWIG -> {
                // A reversible field observation: the same living entity stays in the level, never cloned into an item.
                if(stack.is(Items.GLASS_BOTTLE) && observed==0) { observed=100; signal(1); setDeltaMovement(Vec3.ZERO); hint(p,"observe"); return InteractionResult.SUCCESS; }
                if(stack.isEmpty() && observed>0) { observed=0; signal(0); hint(p,"release"); complete(p); return InteractionResult.SUCCESS; }
            }
            case GLUMBUMBLE -> {
                if(stack.is(Items.GLASS_BOTTLE)) {
                    if(syrup>=3 && hive!=null && l.hasChunkAt(hive) && nest(l.getBlockState(hive)) && near(Vec3.atCenterOf(hive),2.5)) {
                        syrup--; p.setItemInHand(hand,ItemUtils.createFilledResult(stack,p,CoastBeasts.SYRUP.getDefaultInstance())); puff(l); hint(p,"harvest"); complete(p);
                    } else hint(p,"reserve");
                    return InteractionResult.SUCCESS;
                }
            }
        }
        return super.mobInteract(p,hand);
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out); if(den!=null) out.store("CoastDen",BlockPos.CODEC,den); if(bait!=null) out.store("CoastBait",BlockPos.CODEC,bait); if(hive!=null) out.store("CoastNest",BlockPos.CODEC,hive);
        out.putBoolean("CoastRecovered",recovered);out.putBoolean("CoastDressed",dressed);out.putInt("CoastSyrup",syrup);out.putInt("CoastStingDelay",stingDelay);out.putInt("CoastRest",rest);
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);den=in.read("CoastDen",BlockPos.CODEC).orElse(null);bait=in.read("CoastBait",BlockPos.CODEC).orElse(null);hive=in.read("CoastNest",BlockPos.CODEC).orElse(null);
        recovered=in.getBooleanOr("CoastRecovered",false); dressed=in.getBooleanOr("CoastDressed",false); syrup=Math.clamp(in.getIntOr("CoastSyrup",0),0,4);stingDelay=Math.clamp(in.getIntOr("CoastStingDelay",0),0,120);rest=Math.clamp(in.getIntOr("CoastRest",0),0,80);
    }
}
