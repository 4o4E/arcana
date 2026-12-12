package dev.mcharry.arcana.beast.lake;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.server.level.ServerPlayer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.*;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/** A water horse follows a swimmer, never the other way around. No passenger or movement hooks. */
public final class Kelpie extends LakeAnimal {
    static final int DURATION = 80, INSPECTION = 240;
    private static final EntityDataAccessor<Boolean> SWIM_FORM = SynchedEntityData.defineId(Kelpie.class, EntityDataSerializers.BOOLEAN);
    private final Map<UUID,Long> identified = new HashMap<>();
    private UUID swimmer;
    private long until;
    public Kelpie(EntityType<? extends Kelpie> type, Level level) { super(type,level); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(SWIM_FORM,false); }
    public boolean swimForm() { return entityData.get(SWIM_FORM); }
    @Override boolean engaged() { return swimmer != null; }
    private boolean safeWater(Player p) {
        return nearby(p) && !p.isPassenger() && !p.isShiftKeyDown() && p.getAirSupply() > 120
                && level().getFluidState(p.blockPosition()).is(FluidTags.WATER) && level().getFluidState(p.blockPosition().below()).is(FluidTags.WATER);
    }
    private void end() { swimmer = null; until = 0; getNavigation().stop(); }
    @Override public void interruptForPossession() {
        end(); identified.clear(); entityData.set(SWIM_FORM,false);
    }
    @Override protected InteractionResult mobInteract(Player p, InteractionHand hand) {
        if (interrupted()) return InteractionResult.FAIL;
        if (hand != InteractionHand.MAIN_HAND) return super.mobInteract(p,hand);
        var item = p.getItemInHand(hand);
        if (!item.isEmpty() && !item.is(Items.SEAGRASS) && !item.is(Items.LEAD)) return super.mobInteract(p,hand);
        if (level() instanceof ServerLevel server && nearby(p)) {
            long now = server.getGameTime();
            if (p.getUUID().equals(swimmer)) { end(); hint(p,"leave"); }
            else if (item.is(Items.SEAGRASS)) {
                identified.put(p.getUUID(), now + INSPECTION);
                server.sendParticles(ParticleTypes.BUBBLE, getX(), getEyeY(), getZ(), 8,.25,.12,.2,.03);
                hint(p,"identified");
            } else if (item.isEmpty() && !engaged() && identified.getOrDefault(p.getUUID(),0L) > now && safeWater(p)) {
                identified.remove(p.getUUID()); swimmer = p.getUUID(); until = now + DURATION;
                getNavigation().stop(); hint(p,"swim");
                if (p instanceof ServerPlayer player) FieldLessons.complete(player,"kelpie");
            } else hint(p,"inspect_hint");
        }
        return InteractionResult.SUCCESS;
    }
    @Override public void tick() {
        super.tick();
        if (level() instanceof ServerLevel server) updateSwim(server, server.getGameTime());
    }
    void updateSwim(ServerLevel server, long now) {
        if (interrupted()) {
            if (engaged() || swimForm() || !identified.isEmpty()) interruptForPossession();
            return;
        }
        if (tickCount % 20 == 0) identified.values().removeIf(expires -> expires <= now);
        if (engaged()) {
            Player p = server.getPlayerByUUID(swimmer);
            if (p == null || now >= until || !safeWater(p)) { end(); }
            else {
                getLookControl().setLookAt(p,30,20);
                if (tickCount % 5 == 0) {
                    // Follow at a respectful distance. Never alter the swimmer's velocity, air, position or inputs.
                    if (distanceToSqr(p) > 5) getNavigation().moveTo(p,.9); else getNavigation().stop();
                    server.sendParticles(ParticleTypes.BUBBLE,getX(),getY()+.65,getZ(),4,.3,.12,.3,.02);
                }
            }
        }
        entityData.set(SWIM_FORM,engaged() || (isInWater() && server.getFluidState(blockPosition().above(2)).is(FluidTags.WATER)));
    }
}
