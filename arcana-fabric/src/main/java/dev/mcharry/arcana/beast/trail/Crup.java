package dev.mcharry.arcana.beast.trail;

import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

public final class Crup extends TrailBeast {
    private BlockPos post;
    Crup(EntityType<? extends Crup> type,Level level) { super(type,level); }
    @Override void think(ServerLevel w) {
        if (keeper==null || tickCount%10!=0) return;
        Player owner=w.getPlayerByUUID(keeper);
        if (post==null) { pose(0); if (owner!=null && distanceToSqr(owner)>6.25) getNavigation().moveTo(owner,1.15); return; }
        Vec3 station=Vec3.atBottomCenterOf(post);
        if (position().distanceToSqr(station)>4) { walk(station,1.1); pose(0); return; }
        var threat=w.getEntitiesOfClass(Monster.class,getBoundingBox().inflate(9),m->m.isAlive() && !m.isInvisible() && hasLineOfSight(m))
                .stream().min(Comparator.comparingDouble(m->distanceToSqr(m))).orElse(null);
        if (threat==null) { pose(0); return; }
        getLookControl().setLookAt(threat,55,45);
        if (trailPose()==0 || tickCount%60==0) { playSound(SoundEvents.WOLF_AMBIENT_BABY.value(),1f,1.25f); if (owner!=null && distanceToSqr(owner)<32*32) { note(owner,"crup.alarm"); lesson(owner,"crup"); } }
        pose(1); // Never assign an attack target or chase past the post.
    }
    @Override boolean interactTrail(ServerLevel w,Player p,InteractionHand h) {
        var held=p.getItemInHand(h);
        if (keeper==null && held.is(Items.BONE)) { held.consume(1,p); bind(p); post=blockPosition(); puffs(w,ParticleTypes.HEART,3); note(p,"crup.guard"); return true; }
        if (!owns(p) || !held.isEmpty()) return false;
        post=post==null ? blockPosition() : null; pose(0); getNavigation().stop(); note(p,post==null?"crup.recall":"crup.guard"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); if(post!=null) out.store("TrailPost",BlockPos.CODEC,post); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); post=in.read("TrailPost",BlockPos.CODEC).orElse(null); }
}
