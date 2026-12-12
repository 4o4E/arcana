package dev.mcharry.arcana.beast.lake;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.*;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** A shoal is one entity. Only an explicit request from a sole pilot can start a mooring. */
public final class Ramora extends LakeAnimal {
    static final int DURATION = 120;
    private static final EntityDataAccessor<Integer> BOAT = SynchedEntityData.defineId(Ramora.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> PILOT = SynchedEntityData.defineId(Ramora.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Long> END = SynchedEntityData.defineId(Ramora.class, EntityDataSerializers.LONG);
    public Ramora(EntityType<? extends Ramora> type, Level level) { super(type, level); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(BOAT,-1); b.define(PILOT,-1); b.define(END,0L); }
    @Override boolean engaged() { return entityData.get(BOAT) != -1; }
    private boolean eligible(Player p, AbstractBoat b) {
        if (!nearby(p) || !b.isAlive() || b.getControllingPassenger() != p || b.getPassengers().size() != 1 || p.isShiftKeyDown()
                || b.isUnderWater() || b.getPaddleState(0) || b.getPaddleState(1)) return false;
        if (!level().getFluidState(b.blockPosition()).is(FluidTags.WATER) && !level().getFluidState(b.blockPosition().below()).is(FluidTags.WATER)) return false;
        if (p instanceof ServerPlayer sp) {
            var input = sp.getLastClientInput();
            if (input.forward() || input.backward() || input.left() || input.right() || input.shift()) return false;
        }
        return true;
    }
    private void release() { entityData.set(BOAT,-1); entityData.set(PILOT,-1); entityData.set(END,0L); }
    @Override public void interruptForPossession() { release(); getNavigation().stop(); }
    @Override protected InteractionResult mobInteract(Player p, InteractionHand hand) {
        if (interrupted()) return InteractionResult.FAIL;
        if (hand != InteractionHand.MAIN_HAND || !p.getItemInHand(hand).isEmpty()) return super.mobInteract(p,hand);
        if (!level().isClientSide()) {
            if (engaged() && entityData.get(PILOT) == p.getId()) { release(); hint(p,"unmoored"); }
            else if (!engaged() && p.getVehicle() instanceof AbstractBoat b && eligible(p,b) && b.getKnownMovement().horizontalDistanceSqr() < .016) {
                entityData.set(BOAT,b.getId()); entityData.set(PILOT,p.getId()); entityData.set(END,level().getGameTime()+DURATION);
                getNavigation().stop(); hint(p,"moored");
                if (p instanceof ServerPlayer pilot) FieldLessons.complete(pilot,"ramora");
            } else hint(p,"moor_hint");
        }
        return InteractionResult.SUCCESS;
    }
    static Vec3 damp(Vec3 v) { return new Vec3(v.x*.2, v.y, v.z*.2); }
    @Override public void tick() {
        super.tick();
        if (!engaged()) return;
        if (interrupted()) {
            if (!level().isClientSide()) interruptForPossession();
            return;
        }
        if (!(level().getEntity(entityData.get(BOAT)) instanceof AbstractBoat b) || !(b.getControllingPassenger() instanceof Player p)
                || p.getId() != entityData.get(PILOT) || level().getGameTime() >= entityData.get(END) || !eligible(p,b)) {
            if (!level().isClientSide()) release();
            return;
        }
        // Vanilla simulates an occupied boat on its driver's client. Never write to a remote boat or to a player.
        if (!level().isClientSide() || p.isLocalPlayer()) b.setDeltaMovement(damp(b.getDeltaMovement()));
        if (level() instanceof ServerLevel server) {
            getMoveControl().setWantedPosition(b.getX(),b.getY()-.65,b.getZ(),.85);
            if (tickCount % 8 == 0) server.sendParticles(ParticleTypes.BUBBLE,getX(),getY()+.18,getZ(),3,.25,.05,.2,.015);
        }
    }
}
