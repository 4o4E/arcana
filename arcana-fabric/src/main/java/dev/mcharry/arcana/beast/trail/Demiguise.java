package dev.mcharry.arcana.beast.trail;

import java.util.UUID;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.*;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class Demiguise extends TrailBeast {
    private final java.util.Map<UUID,Integer> watchers=new java.util.HashMap<>();
    private long lastSample=Long.MIN_VALUE;
    private UUID observer;
    private Vec3 last, heading;
    private int advances, quiet, calm;
    Demiguise(EntityType<? extends Demiguise> type, Level level) { super(type,level); }
    @Override public boolean isInvisible() { return super.isInvisible() || (!isNoAi() && trailPose()==1); }
    @Override void think(ServerLevel w) {
        if (tickCount%4!=0) return;
        Player p=w.getNearestPlayer(this,10); // Actual observed positions, not player input or facing.
        observe(w,p!=null && !p.isSpectator() && !p.isInvisible() && hasLineOfSight(p) ? p : null);
        if (lastSample!=w.getGameTime()-4 || isInvisible()) watchers.clear();
        lastSample=w.getGameTime();
        if (isInvisible()) return;
        watchers.keySet().removeIf(id -> w.getPlayerByUUID(id)==null);
        for (var watcher:w.players()) {
            var id=watcher.getUUID();
            if (watcher.isSpectator() || !watcher.isAlive() || !watcher.isShiftKeyDown() || watcher.isSprinting()
                    || distanceToSqr(watcher)>64 || watcher.position().distanceToSqr(watcher.oldPosition())>.0004
                    || dev.mcharry.arcana.effect.SpellEffects.restrained(watcher) || !watcher.hasLineOfSight(this)
                    || watcher.getLookAngle().dot(getEyePosition().subtract(watcher.getEyePosition()).normalize())<.94) {
                watchers.remove(id); continue;
            }
            int count=watchers.getOrDefault(id,0);
            if (count<15) watchers.put(id,count+1);
            if (count==14) lesson(watcher,"demiguise");
        }
    }
    void observe(ServerLevel w, Player p) {
        if (calm>0) calm--;
        boolean approaching=false;
        if (p!=null && p.getUUID().equals(observer)) {
            Vec3 here=p.position(), step=here.subtract(last).multiply(1,0,1), towards=position().subtract(last).multiply(1,0,1);
            Vec3 dir=step.normalize();
            approaching=step.lengthSqr()>.016 && step.lengthSqr()<6.25 && dir.dot(towards.normalize())>.84
                    && (heading==null || dir.dot(heading)>.86);
            heading=step.lengthSqr()>.016 ? dir : null;
        } else { heading=null; advances=0; }
        observer=p==null ? null : p.getUUID(); last=p==null ? null : p.position();
        advances=approaching ? advances+1 : 0;
        if (trailPose()==0 && calm==0 && advances>=2) {
            pose(1); quiet=0;
            Vec3 side=new Vec3(-heading.z,0,heading.x).scale(getRandom().nextBoolean()?1:-1);
            Vec3 dest=position().add(side.scale(3)).add(heading.scale(1.2));
            if (!getNavigation().moveTo(dest.x,dest.y,dest.z,1.45)) walk(position().subtract(side.scale(3)),1.45);
        }
        if (trailPose()==1) {
            puffs(w,ParticleTypes.POOF,2);
            if (w.isRainingAt(blockPosition())) puffs(w,ParticleTypes.SPLASH,5);
            quiet=approaching ? 0 : quiet+1;
            if (quiet>=3) { pose(0); calm=5; getNavigation().stop(); }
        }
    }
    @Override boolean interactTrail(ServerLevel w,Player p,InteractionHand h) {
        var food=p.getItemInHand(h);
        if (food.isEmpty()) { note(p,"demiguise.watch"); return true; }
        if (!p.isShiftKeyDown() || !food.is(Items.SWEET_BERRIES) || calm>5) return false;
        food.consume(1,p); pose(0); calm=30; advances=0; getNavigation().stop(); heal(2); puffs(w,ParticleTypes.HAPPY_VILLAGER,4); note(p,"demiguise.calm"); return true;
    }
}
