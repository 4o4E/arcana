package dev.mcharry.arcana.beast.trail;

import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

public final class Unicorn extends TrailBeast {
    private static final EntityDataAccessor<Boolean> FOAL=SynchedEntityData.defineId(Unicorn.class,EntityDataSerializers.BOOLEAN);
    private int alert, ageLeft;
    private long nextBrush;
    Unicorn(EntityType<? extends Unicorn> type,Level level) { super(type,level); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(FOAL,false); }
    public boolean foal() { return entityData.get(FOAL); }
    void age(int n) { ageLeft=n; entityData.set(FOAL,n>0); getAttribute(Attributes.SCALE).setBaseValue(n>0?.60:1); }
    @Override public SpawnGroupData finalizeSpawn(ServerLevelAccessor w,DifficultyInstance diff,EntitySpawnReason why,SpawnGroupData group) {
        var result=super.finalizeSpawn(w,diff,why,group); age(getRandom().nextInt(4)==0 ? 24000 : 0); return result;
    }
    static boolean waterNearby(BlockGetter level,BlockPos pos) {
        for(var test:BlockPos.betweenClosed(pos.offset(-4,-1,-4),pos.offset(4,0,4))) if(level.getFluidState(test).is(FluidTags.WATER)) return true;
        return false;
    }
    @Override void think(ServerLevel w) {
        if(ageLeft>0 && --ageLeft==0) age(0);
        if(tickCount%10!=0) return;
        var runner=w.getEntitiesOfClass(Player.class,getBoundingBox().inflate(10),p->p.isSprinting() && !p.isSpectator() && !p.isInvisible() && hasLineOfSight(p))
                .stream().min(Comparator.comparingDouble(p->distanceToSqr(p))).orElse(null);
        if(runner!=null) {
            var herd=w.getEntitiesOfClass(Unicorn.class,getBoundingBox().inflate(8),u->u.free());
            var young=herd.stream().filter(Unicorn::foal).min(Comparator.comparingDouble(u->distanceToSqr(u))).orElse(null);
            for(var u:herd) {
                Vec3 away=u.position().subtract(runner.position()).multiply(1,0,1).normalize();
                if (!u.foal() && young!=null && u.alert==0) { u.walk(young.position().add(runner.position().subtract(young.position()).normalize().scale(1.6)),1.25); u.pose(1); }
                else { u.walk(u.position().add(away.scale(6)),1.5); u.pose(2); }
                u.alert=6;
            }
        } else if(alert>0) { if(--alert==0) { getNavigation().stop(); pose(0); } }
        else pose(waterNearby(w,blockPosition()) ? 3 : 0);
    }
    @Override boolean interactTrail(ServerLevel w,Player p,InteractionHand h) {
        if(foal() || alert!=0 || trailPose()!=3 || !p.isShiftKeyDown() || !p.getItemInHand(h).is(Items.BRUSH) || w.getGameTime()<nextBrush) return false;
        nextBrush=w.getGameTime()+24000; spawnAtLocation(w,new ItemStack(Items.STRING)); puffs(w,ParticleTypes.HAPPY_VILLAGER,5); note(p,"unicorn.brush"); lesson(p,"unicorn"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); out.putInt("TrailFoalAge",ageLeft); out.putLong("TrailNextBrush",nextBrush); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); age(in.getIntOr("TrailFoalAge",0)); nextBrush=in.getLongOr("TrailNextBrush",0L); }
}
