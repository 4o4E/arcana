package dev.mcharry.arcana.beast.wood;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;

public final class Puffskein extends WoodBeast {
    private long nextGroom, quietUntil;
    Puffskein(EntityType<? extends Puffskein> type, Level level) { super(type,level); }
    @Override protected void behave(ServerLevel w) {
        if (tickCount%10!=0) return;
        long now=w.getGameTime();
        if (hurtTime>0 || !w.getEntitiesOfClass(PrimedTnt.class,getBoundingBox().inflate(7)).isEmpty()) quietUntil=now+80;
        if (now<quietUntil) { pose(3); getNavigation().stop(); return; }
        if (Math.floorMod(now+getId()*7L,1200)<240) {
            if (!near(den,1.15)) { pose(1); walk(den,.85); } else { pose(2); getNavigation().stop(); }
            return;
        }
        var p=friend==null?null:w.getPlayerByUUID(friend);
        if (p!=null && !p.isSpectator() && near(den,14) && den.closerToCenterThan(p.position(),13) && distanceToSqr(p)>2.3) {
            pose(1); getNavigation().moveTo(p,1.08); return;
        }
        pose(0); if (!near(den,2) && (p==null || distanceToSqr(p)>25)) walk(den,.85); else getNavigation().stop();
    }
    @Override protected boolean touch(ServerLevel w, Player p, InteractionHand hand) {
        var s=p.getItemInHand(hand); long now=w.getGameTime();
        if (now<quietUntil) { tell(p,"puff_quiet"); return true; }
        if (s.is(Items.SWEET_BERRIES) && (friend==null || friend(p))) {
            s.consume(1,p); friend=p.getUUID(); signal(w,ParticleTypes.HEART,4); tell(p,"puff_friend"); return true;
        }
        if (s.is(Items.BRUSH) && friend(p)) {
            if (now>=nextGroom) { var fluff=spawnAtLocation(w,Items.STRING); if(fluff!=null) { fluff.setTarget(p.getUUID()); nextGroom=now+12000; signal(w,ParticleTypes.POOF,3); lesson(p,"puffskein"); } }
            else tell(p,"puff_groom"); return true;
        }
        if (!s.isEmpty()) return false;
        playSound(SoundEvents.ALLAY_AMBIENT_WITH_ITEM,.45f,1.48f); signal(w,ParticleTypes.NOTE,1); tell(p,friend(p)?"puff_purr":"puff_food"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); out.putLong("WoodNextGroom",nextGroom); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); nextGroom=in.getLongOr("WoodNextGroom",0); }
}
