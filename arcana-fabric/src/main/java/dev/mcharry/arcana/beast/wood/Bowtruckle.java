package dev.mcharry.arcana.beast.wood;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;

public final class Bowtruckle extends WoodBeast {
    private BlockPos host, perch;
    private UUID intruder;
    private long warnUntil, revealUntil, nextTwig;
    Bowtruckle(EntityType<? extends Bowtruckle> type, Level level) { super(type,level); }
    private void findHost(ServerLevel w) {
        BlockPos best = null, stand = null; double dist = Double.MAX_VALUE;
        for (var p : BlockPos.betweenClosed(den.offset(-6,-2,-6), den.offset(6,3,6))) {
            if (!w.hasChunkAt(p) || !w.getBlockState(p).is(BlockTags.LOGS)) continue;
            for (var d : Direction.Plane.HORIZONTAL) {
                var side = p.relative(d);
                if (!w.hasChunkAt(side) || !w.getBlockState(side).isAir() || !w.getBlockState(side.below()).isFaceSturdy(w,side.below(),Direction.UP)) continue;
                double score = side.distSqr(blockPosition());
                if (score < dist) { dist=score; best=p.immutable(); stand=side; }
            }
        }
        host=best; perch=stand;
    }
    // AFTER is emitted for a completed break, never merely for an attempt in a protected claim.
    void hostBroken(Player player, BlockPos pos) {
        if (!free() || player.isSpectator() || host==null || !host.equals(pos) || !near(host, 6)) return;
        intruder=player.getUUID(); warnUntil=level().getGameTime()+55; pose(2);
        playSound(SoundEvents.BAMBOO_BREAK,.6f,1.6f); tell(player,"tree_warning");
    }
    @Override protected void behave(ServerLevel w) {
        if (tickCount % 8 != 0) return;
        long now=w.getGameTime();
        if (intruder!=null) {
            var p=w.getPlayerByUUID(intruder);
            if (now < warnUntil && p!=null && !p.isSpectator() && near(host,5) && host.closerToCenterThan(p.position(),5)) {
                getLookControl().setLookAt(p); if (distanceToSqr(p)>2) getNavigation().moveTo(p,1.18); else { getNavigation().stop(); if (onGround()) getJumpControl().jump(); }
                signal(w,ParticleTypes.ANGRY_VILLAGER,1); return;
            }
            intruder=null; getNavigation().stop();
        }
        if ((host==null || !w.getBlockState(host).is(BlockTags.LOGS)) && (tickCount%80 == 8)) findHost(w);
        if (host==null || perch==null) { pose(0); if (!near(den,2)) walk(den,.8); return; }
        if (!near(perch,.95)) { pose(0); walk(perch,.87); }
        else { getNavigation().stop(); pose(now<revealUntil ? 1 : 3); }
    }
    @Override protected boolean touch(ServerLevel w, Player p, InteractionHand hand) {
        var stack=p.getItemInHand(hand); long now=w.getGameTime();
        if (stack.is(Items.SPIDER_EYE)) {
            stack.consume(1,p); friend=p.getUUID(); intruder=null; getNavigation().stop(); revealUntil=now+600; pose(1);
            // A real resting period at its tree must elapse before the first shed twig.
            if (nextTwig==0) nextTwig=now+600;
            signal(w,ParticleTypes.HAPPY_VILLAGER,7); tell(p,"tree_trust"); markTree(w); return true;
        }
        if (!stack.isEmpty()) return false;
        if (!friend(p)) { tell(p,"tree_food"); return true; }
        revealUntil=now+160; pose(1);
        if (host==null || !w.getBlockState(host).is(BlockTags.LOGS) || !near(host,3.2)) { tell(p,"tree_search"); return true; }
        markTree(w);
        if (p.isShiftKeyDown() && now>=nextTwig) {
            var twig=spawnAtLocation(w,Items.STICK); if (twig!=null) { twig.setTarget(p.getUUID()); nextTwig=now+24000; tell(p,"tree_twig"); lesson(p,"bowtruckle"); }
        } else tell(p,"tree_mark");
        return true;
    }
    private void markTree(ServerLevel w) { if (host!=null && w.getBlockState(host).is(BlockTags.LOGS)) w.sendParticles(ParticleTypes.HAPPY_VILLAGER,host.getX()+.5,host.getY()+1,host.getZ()+.5,14,.5,.65,.5,.015); }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); if(host!=null)out.store("WoodHost",BlockPos.CODEC,host); if(perch!=null)out.store("WoodPerch",BlockPos.CODEC,perch); out.putLong("WoodNextTwig",nextTwig); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); host=in.read("WoodHost",BlockPos.CODEC).orElse(null); perch=in.read("WoodPerch",BlockPos.CODEC).orElse(null); nextTwig=in.getLongOr("WoodNextTwig",0); }
}
