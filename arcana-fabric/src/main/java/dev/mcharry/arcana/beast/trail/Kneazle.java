package dev.mcharry.arcana.beast.trail;

import dev.mcharry.arcana.effect.SpellEffects;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;

public final class Kneazle extends TrailBeast {
    public static final String DISGUISED = "arcana.trail.disguised_npc";
    public static final String INVESTIGATED = "arcana.trail.investigated_npc";
    // An identity check is private to the keeper's cat. Never alter a real villager for practice.
    private UUID practice;
    private long deadline;
    private Villager suspect;
    Kneazle(EntityType<? extends Kneazle> type,Level level) { super(type,level); }

    public boolean canPossessNow() { return practice == null || level().getGameTime() >= deadline; }
    private boolean available(Villager v) {
        return v.isAlive() && v.level()==level() && !v.isTrading() && !SpellEffects.restrained(v)
                && !SpellEffects.isProxy(v) && distanceToSqr(v)<=64 && hasLineOfSight(v);
    }
    private boolean marked(Villager v) {
        return v.entityTags().contains(DISGUISED) && !v.entityTags().contains(INVESTIGATED);
    }
    private void track(Villager next) {
        if (next!=null) {
            getLookControl().setLookAt(next,45,45);
            if (next!=suspect || tickCount%80==0) playSound(SoundEvents.CAT_HISS_BABY.value(),.65f,1.05f);
            if (distanceToSqr(next)>3) getNavigation().moveTo(next,1.1); else getNavigation().stop();
        }
        suspect=next; pose(next==null?0:1);
    }
    @Override void think(ServerLevel w) {
        if (tickCount%10!=0) return;
        if (w.getGameTime()>=deadline) practice=null;
        var owner=keeper==null?null:w.getPlayerByUUID(keeper);
        Villager next=null;
        if (practice!=null) {
            if (w.getEntity(practice) instanceof Villager v && available(v)) next=v;
        } else {
            next=w.getEntitiesOfClass(Villager.class,getBoundingBox().inflate(8),v->marked(v) && available(v))
                    .stream().min(Comparator.comparingDouble(v->distanceToSqr(v))).orElse(null);
        }
        track(next);
        if (owner==null || owner.isSpectator()) return;
        if (next==null && distanceToSqr(owner)>6.25) getNavigation().moveTo(owner,1.1);
        if (next!=null && owner instanceof ServerPlayer sp && distanceToSqr(owner)<100 && owner.hasLineOfSight(next))
            w.sendParticles(sp,ParticleTypes.ENCHANT,false,false,next.getX(),next.getEyeY()+.45,next.getZ(),4,.18,.1,.18,.02);
    }
    @Override boolean interactTrail(ServerLevel w,Player p,InteractionHand h) {
        var held=p.getItemInHand(h);
        if (keeper==null && held.is(Items.COD) && p.getOffhandItem().is(Items.BOWL)) {
            held.consume(1,p); bind(p); puffs(w,ParticleTypes.HEART,4); note(p,"kneazle.trust"); return true;
        }
        if (!owns(p)) return false;
        if (held.is(Items.PAPER)) {
            var choices=w.getEntitiesOfClass(Villager.class,getBoundingBox().inflate(8),
                    v->available(v) && !v.isBaby() && !v.entityTags().contains(DISGUISED) && p.hasLineOfSight(v));
            if (choices.isEmpty()) { note(p,"kneazle.no_candidate"); return true; }
            var v=choices.get(getRandom().nextInt(choices.size()));
            practice=v.getUUID(); deadline=w.getGameTime()+1200;
            track(v); note(p,"kneazle.started"); return true;
        }
        if (!held.isEmpty()) return false;
        if (suspect==null || !available(suspect) || (practice!=null ? !suspect.getUUID().equals(practice)
                || w.getGameTime()>=deadline : !marked(suspect))) { note(p,"kneazle.rest"); return true; }
        if (p.distanceToSqr(suspect)>9 || !p.hasLineOfSight(suspect)) { note(p,"kneazle.look"); return true; }
        if (practice==null) suspect.addTag(INVESTIGATED); // legacy authored clues only
        practice=null; track(null); getNavigation().stop(); note(p,"kneazle.found"); lesson(p,"kneazle"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        if (practice!=null) { out.store("TrailClue",UUIDUtil.CODEC,practice); out.putLong("TrailDeadline",deadline); }
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        practice=in.read("TrailClue",UUIDUtil.CODEC).orElse(null); deadline=in.getLongOr("TrailDeadline",0);
    }
}
