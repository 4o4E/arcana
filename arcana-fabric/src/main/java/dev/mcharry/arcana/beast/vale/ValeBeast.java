package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.effect.SpellEffects;
import java.util.UUID;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.*;

public abstract class ValeBeast extends PathfinderMob {
    private static final EntityDataAccessor<Integer> POSTURE = SynchedEntityData.defineId(ValeBeast.class,EntityDataSerializers.INT);
    private BlockPos den;
    private String dimension;
    protected UUID keeper;
    ValeBeast(EntityType<? extends ValeBeast> type, Level level) { super(type,level); setPersistenceRequired(); }
    @Override public boolean canUsePortal(boolean passengers) { return false; }
    @Override public LivingEntity getControllingPassenger() { return null; }
    @Override protected boolean canAddPassenger(Entity e) { return !(this instanceof Runespoor) && !isVehicle() && e instanceof Player p && (level().isClientSide() || trusts(p)); }
    public boolean trusts(Player p) { return p.getUUID().equals(keeper); }
    public boolean canPossessNow() { return isAlive() && !isNoAi() && !isVehicle() && !isPassenger() && !SpellEffects.restrained(this); }
    boolean withinRange(Vec3 point) { return local(point,8); }
    public int posture() { return entityData.get(POSTURE); }
    protected void posture(int n) { entityData.set(POSTURE,n); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(POSTURE,0); }
    final BlockPos den() {
        if (den == null) { den = blockPosition().immutable(); dimension = level().dimension().identifier().toString(); }
        return den;
    }
    final boolean local(Vec3 p, int radius) { return Vec3.atBottomCenterOf(den()).distanceToSqr(p) <= radius*radius && level().dimension().identifier().toString().equals(dimension); }
    static boolean clear(ServerLevel w, Entity mover, AABB swept, int floor, Entity... excluded) {
        AABB b = swept.deflate(.0001);
        BlockPos lo = BlockPos.containing(b.minX, floor, b.minZ), hi = BlockPos.containing(b.maxX,b.maxY,b.maxZ);
        if (!w.isInWorldBounds(lo) || !w.isInWorldBounds(hi) || !w.hasChunksAt(lo,hi)
                || !w.getWorldBorder().isWithinBounds(b.minX,b.minZ) || !w.getWorldBorder().isWithinBounds(b.maxX,b.maxZ)) return false;
        for (BlockPos pos : BlockPos.betweenClosed(lo,hi)) {
            var s = w.getBlockState(pos);
            if (pos.getY() == floor) {
                if (!(s.is(Blocks.STONE) || s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.CHISELED_STONE_BRICKS) || s.is(Blocks.STONE_BRICKS) || s.is(Blocks.SMOOTH_STONE) || s.is(Blocks.ANDESITE) || s.is(Blocks.COBBLESTONE) || s.is(Blocks.DEEPSLATE))) return false;
            } else if (!s.isAir()) return false;
        }
        return w.getEntities(mover,swept, e -> e.isAlive() && !java.util.Arrays.asList(excluded).contains(e) && !e.isSpectator() && !mover.isPassengerOfSameVehicle(e) && (e instanceof LivingEntity || e.canBeCollidedWith(mover))).isEmpty();
    }
    final AABB travelBox() {
        AABB box = getBoundingBox();
        if (getFirstPassenger() instanceof Player p) box = box.minmax(p.getBoundingBox().move(getPassengerRidingPosition(p).subtract(p.position())));
        return box;
    }
    final boolean safe(ServerLevel w, Vec3 step) { return withinRange(position()) && withinRange(position().add(step)) && Math.abs(getY()-Math.rint(getY())) < .015 && clear(w,this,travelBox().expandTowards(step),blockPosition().getY()-1); }
    final boolean step(ServerLevel w, Vec3 delta) {
        if (delta.lengthSqr()<.000001 || !safe(w,delta)) return false;
        float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z)); setYRot(yaw); setYBodyRot(yaw); setYHeadRot(yaw);
        move(MoverType.SELF,delta); return true;
    }
    final boolean mount(ServerLevel w, Player p) {
        AABB passenger = p.getBoundingBox().move(getPassengerRidingPosition(p).subtract(p.position()));
        // Check the prospective rider separately so their current body does not obstruct mounting.
        if (!clear(w,p,passenger,blockPosition().getY()-1,this) || !withinRange(position())) return false;
        return p.startRiding(this);
    }
    static void hint(Player p,String key) { if (p instanceof ServerPlayer sp && sp.connection != null) sp.sendOverlayMessage(Component.translatable("arcana.vale."+key)); }
    final boolean canAct(Player p) { return p.level()==level() && p.isAlive() && !p.isSpectator() && !SpellEffects.actionsLocked(p) && !SpellEffects.compelled(p); }
    @Override protected final void customServerAiStep(ServerLevel w) {
        super.customServerAiStep(w); den();
        if (!isAlive() || SpellEffects.actionsLocked(this) || SpellEffects.compelled(this) || !withinRange(position())) { posture(0); return; }
        if (getFirstPassenger() instanceof Player p && (!canAct(p) || !trusts(p))) p.stopRiding();
        think(w);
    }
    protected abstract void think(ServerLevel w);
    protected abstract boolean touch(ServerLevel w, Player p, InteractionHand hand);
    @Override protected final InteractionResult mobInteract(Player p, InteractionHand hand) {
        if (p.isSpectator() || !isAlive()) return InteractionResult.PASS;
        if (!(level() instanceof ServerLevel w)) return InteractionResult.SUCCESS;
        if (isNoAi() || !canAct(p) || SpellEffects.actionsLocked(this) || SpellEffects.compelled(this) || !withinRange(position()) || distanceToSqr(p)>25 || !hasLineOfSight(p)) return InteractionResult.FAIL;
        return touch(w,p,hand) ? InteractionResult.SUCCESS : super.mobInteract(p,hand);
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); if(den!=null){out.store("ValeDen",BlockPos.CODEC,den); out.putString("ValeDimension",dimension);} if(keeper!=null)out.store("ValeKeeper",UUIDUtil.CODEC,keeper); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); den=in.read("ValeDen",BlockPos.CODEC).orElse(null); dimension=in.getStringOr("ValeDimension",""); keeper=in.read("ValeKeeper",UUIDUtil.CODEC).orElse(null); }
}
