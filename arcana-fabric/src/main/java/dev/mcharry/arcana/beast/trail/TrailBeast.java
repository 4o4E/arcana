package dev.mcharry.arcana.beast.trail;

import dev.mcharry.arcana.effect.SpellEffects;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

public abstract class TrailBeast extends PathfinderMob {
    private static final EntityDataAccessor<Integer> POSE = SynchedEntityData.defineId(TrailBeast.class, EntityDataSerializers.INT);
    UUID keeper;
    protected TrailBeast(EntityType<? extends TrailBeast> type, Level level) { super(type, level); }
    @Override protected void registerGoals() { goalSelector.addGoal(0,new FloatGoal(this)); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(POSE,0); }
    public int trailPose() { return entityData.get(POSE); }
    void pose(int value) { entityData.set(POSE,value); }
    final boolean free() { return isAlive() && !isNoAi() && !SpellEffects.restrained(this) && !SpellEffects.isProxy(this); }
    static void lesson(Player player, String species) {
        if (player instanceof ServerPlayer sp) dev.mcharry.arcana.nature.FieldLessons.complete(sp, species);
    }
    @Override protected final void customServerAiStep(ServerLevel world) { super.customServerAiStep(world); if (free()) think(world); }
    abstract void think(ServerLevel world);
    abstract boolean interactTrail(ServerLevel world, Player player, InteractionHand hand);
    @Override protected final InteractionResult mobInteract(Player p, InteractionHand hand) {
        if (!free() || !p.isAlive() || p.isSpectator() || SpellEffects.restrained(p)) return InteractionResult.FAIL;
        if (level() instanceof ServerLevel w && interactTrail(w,p,hand)) return InteractionResult.SUCCESS;
        return super.mobInteract(p,hand);
    }
    void bind(Player p) { keeper=p.getUUID(); setPersistenceRequired(); }
    boolean owns(Player p) { return p.getUUID().equals(keeper); }
    static void note(Player p,String suffix) { if (p instanceof ServerPlayer sp) sp.sendOverlayMessage(Component.translatable("arcana.trail."+suffix)); }
    void walk(Vec3 dest, double speed) { getNavigation().moveTo(dest.x,dest.y,dest.z,speed); }
    void puffs(ServerLevel w,ParticleOptions particle,int count) { w.sendParticles(particle,getX(),getY()+.08,getZ(),count,.2,.04,.2,.01); }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); if (keeper!=null) out.store("TrailKeeper",UUIDUtil.CODEC,keeper); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); keeper=in.read("TrailKeeper",UUIDUtil.CODEC).orElse(null); }
}
