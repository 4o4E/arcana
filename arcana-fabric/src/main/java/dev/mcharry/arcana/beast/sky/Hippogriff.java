package dev.mcharry.arcana.beast.sky;

import dev.mcharry.arcana.effect.SpellEffects;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class Hippogriff extends PathfinderMob {
    private static final EntityDataAccessor<Boolean> BOW = SynchedEntityData.defineId(Hippogriff.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> FLIGHT = SynchedEntityData.defineId(Hippogriff.class, EntityDataSerializers.BOOLEAN);
    static final int SALUTE = 18, REPLY = 24;
    private final LinkedHashSet<UUID> trusted = new LinkedHashSet<>();
    private UUID guest;
    private Vec3 departure;
    private int greeting, distrust;
    private float bowAmount, lastBow;

    public Hippogriff(EntityType<? extends Hippogriff> type, Level level) { super(type, level); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) {
        super.defineSynchedData(b); b.define(BOW, false); b.define(FLIGHT, false);
    }
    @Override protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(4, new WaterAvoidingRandomStrollGoal(this, .8) {
            @Override public boolean canUse() { return !busy() && super.canUse(); }
            @Override public boolean canContinueToUse() { return !busy() && super.canContinueToUse(); }
        });
        goalSelector.addGoal(5, new LookAtPlayerGoal(this, Player.class, 8));
    }
    public boolean canPossessNow() { return !busy(); }
    private boolean busy() { return guest != null || isVehicle() || flying(); }
    public boolean trusts(Player player) { return trusted.contains(player.getUUID()); }
    public boolean saddled() { return !getItemBySlot(EquipmentSlot.SADDLE).isEmpty(); }
    public boolean flying() { return entityData.get(FLIGHT); }
    public float bowAmount(float partial) { return Mth.lerp(partial, lastBow, bowAmount); }
    @Override public boolean removeWhenFarAway(double d) { return false; }

    @Override public void tick() {
        super.tick();
        lastBow = bowAmount;
        bowAmount = Mth.approach(bowAmount, entityData.get(BOW) ? 1 : 0, .10f);
        if (!(level() instanceof ServerLevel world)) return;
        if (getFirstPassenger() instanceof Player p && !rideAllowed(p)) p.stopRiding();
        if (!isVehicle()) departure = null;
        if (distrust > 0) distrust--;
        if (!isAlive() || busyWithoutGuest() || distrust > 0) { endGreeting(); return; }
        ServerPlayer candidate = null;
        double closest = 36;
        for (ServerPlayer p : world.players()) {
            if (guest != null && !guest.equals(p.getUUID()) || !saluting(p)) continue;
            double distance = distanceToSqr(p);
            if (distance <= closest) { closest = distance; candidate = p; }
        }
        if (candidate == null) { endGreeting(); return; }
        guest = candidate.getUUID();
        getNavigation().stop();
        getLookControl().setLookAt(candidate, 35, 35);
        if (++greeting == SALUTE) {
            entityData.set(BOW, true);
            playSound(SoundEvents.HORSE_BREATHE, .65f, .85f);
            hint(candidate, "reply");
        }
        if (greeting >= SALUTE + REPLY) {
            if (trusted.size() == 16) trusted.removeFirst();
            trusted.add(guest); setPersistenceRequired();
            world.sendParticles(ParticleTypes.HEART, getX(), getEyeY(), getZ(), 4, .32, .16, .32, .015);
            hint(candidate, "trusted"); endGreeting();
        }
    }
    private boolean busyWithoutGuest() { return isVehicle() || flying() || isNoAi() || SpellEffects.restrained(this); }
    private boolean saluting(ServerPlayer p) {
        if (!p.isAlive() || p.isSpectator() || p.isPassenger() || trusts(p) || !p.isShiftKeyDown() || p.isSprinting()
                || SpellEffects.restrained(p) || !p.getMainHandItem().isEmpty() || distanceToSqr(p) > 36 || !hasLineOfSight(p)) return false;
        Vec3 towardsFace = getEyePosition().subtract(p.getEyePosition()).normalize();
        return p.getLookAngle().dot(towardsFace) >= .82;
    }
    private void endGreeting() { guest = null; greeting = 0; entityData.set(BOW, false); }
    private static void hint(Player p, String key) { if (!(p instanceof ServerPlayer s) || s.connection != null) p.sendOverlayMessage(Component.translatable("arcana.hippogriff." + key)); }
    private boolean rideAllowed(Player p) {
        return isAlive() && !isNoAi() && p.isAlive() && !p.isSpectator() && saddled() && trusts(p)
                && !SpellEffects.restrained(this) && !SpellEffects.restrained(p);
    }
    @Override protected boolean canAddPassenger(Entity e) { return !isVehicle() && e instanceof Player p && (level().isClientSide() || rideAllowed(p)); }
    // Server owns movement, including when mounted. Player input comes from vanilla's input packet,
    // not a client-supplied vehicle transform. Ordinary AI/Imperio retain vanilla ground movement.
    @Override public LivingEntity getControllingPassenger() { return null; }
    @Override protected InteractionResult mobInteract(Player p, InteractionHand hand) {
        ItemStack held = p.getItemInHand(hand);
        if (!held.isEmpty() && !held.is(Items.SADDLE) && !held.is(Items.RABBIT) && !held.is(Items.SHEARS)) return super.mobInteract(p, hand);
        if (p.isSpectator() || !isAlive() || p.isPassenger() || isVehicle()) return InteractionResult.PASS;
        if (!(level() instanceof ServerLevel world)) return InteractionResult.SUCCESS;
        if (isNoAi() || SpellEffects.restrained(this) || SpellEffects.restrained(p)) return InteractionResult.FAIL;
        if (!trusts(p)) {
            if (distrust == 0) { playSound(SoundEvents.HORSE_ANGRY, .75f, 1.25f); hint(p, "warn"); }
            endGreeting(); distrust = 30; return InteractionResult.SUCCESS;
        }
        if (held.is(Items.SADDLE) && !saddled()) {
            setItemSlot(EquipmentSlot.SADDLE, held.copyWithCount(1)); setGuaranteedDrop(EquipmentSlot.SADDLE);
            held.consume(1, p); playSound(SoundEvents.HORSE_SADDLE.value(), .8f, 1); hint(p, "saddled");
        } else if (p.isShiftKeyDown() && held.is(Items.SHEARS) && saddled()) {
            ItemStack saddle = getItemBySlot(EquipmentSlot.SADDLE); setItemSlot(EquipmentSlot.SADDLE, ItemStack.EMPTY);
            if (!p.getInventory().add(saddle)) spawnAtLocation(world, saddle);
        } else if (held.is(Items.RABBIT) && getHealth() < getMaxHealth()) {
            held.consume(1, p); heal(5); playSound(SoundEvents.HORSE_EAT, .8f, 1.1f);
        } else if (held.isEmpty() && !p.isShiftKeyDown()) {
            if (!saddled()) hint(p, "need_saddle");
            else if (clear(world, p, riderBox(p)) && p.startRiding(this)) { getNavigation().stop(); hint(p, "ride"); }
        } else return InteractionResult.PASS;
        return InteractionResult.SUCCESS;
    }

    @Override public boolean hurtServer(ServerLevel world, DamageSource cause, float amount) {
        if (!super.hurtServer(world, cause, amount)) return false;
        if (cause.getEntity() instanceof Player p) {
            trusted.remove(p.getUUID()); endGreeting(); distrust = 100;
            if (hasPassenger(p)) p.stopRiding();
        }
        return true;
    }
    private AABB riderBox(Player p) {
        Vec3 feet = getPassengerRidingPosition(p).subtract(p.getVehicleAttachmentPoint(this));
        return p.getBoundingBox().move(feet.subtract(p.position()));
    }
    private static boolean clear(ServerLevel world, Entity entity, AABB box) {
        return box.minY >= world.getMinY() && box.maxY <= world.getMaxY() + 1 && world.getWorldBorder().isWithinBounds(box)
                && world.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                && world.noBlockCollision(entity, box);
    }
    @Override public void travel(Vec3 vanillaInput) {
        if (!(level() instanceof ServerLevel world)) { super.travel(vanillaInput); return; }
        if (getFirstPassenger() instanceof ServerPlayer p && rideAllowed(p)) {
            var input = p.getLastClientInput();
            float yaw = Mth.approachDegrees(getYRot(), p.getYRot(), 24);
            setYRot(yaw); setYBodyRot(yaw); setYHeadRot(yaw);
            double advance = (input.forward() ? 1 : 0) - (input.backward() ? .6 : 0);
            double side = ((input.left() ? 1 : 0) - (input.right() ? 1 : 0)) * .72;
            Vec3 plane = Vec3.directionFromRotation(0, yaw).scale(advance).add(Vec3.directionFromRotation(0, yaw - 90).scale(side));
            if (plane.lengthSqr() > 1) plane = plane.normalize();
            if (!flying() && input.jump() && !isInWater()) {
                departure = onGround() ? position() : null;
                entityData.set(FLIGHT, true);
                playSound(SoundEvents.ENDER_DRAGON_FLAP, .45f, 1.6f);
            }
            double climb = input.jump() ? .27 : Mth.clamp(-Math.sin(Math.toRadians(p.getXRot())) * Math.max(0, advance) * .36, -.32, .25);
            if (flying() && !input.jump() && advance == 0) climb = -.055; // idle flight settles rather than parking forever
            if (flying()) {
                Vec3 desired = plane.scale(input.sprint() ? .61 : .40).add(0, climb, 0);
                fly(world, p, getDeltaMovement().lerp(desired, .4));
            } else {
                Vec3 step = plane.scale(input.sprint() ? .36 : .24);
                if (!clear(world, p, riderBox(p).expandTowards(step))) step = Vec3.ZERO;
                setDeltaMovement(step.x, getDeltaMovement().y, step.z); super.travel(Vec3.ZERO);
            }
            return;
        }
        if (flying()) {
            if (!isNoAi() && !SpellEffects.restrained(this)) {
                Vec3 last = getDeltaMovement(); fly(world, null, new Vec3(last.x * .86, -.16, last.z * .86)); return;
            }
            entityData.set(FLIGHT, false);
        }
        super.travel(vanillaInput);
    }
    private void fly(ServerLevel world, Player p, Vec3 step) {
        // Expand the two real collision volumes over the whole displacement, not just their endpoints.
        Vec3 h = new Vec3(step.x, 0, step.z);
        if (!flightClear(world, p, h, Vec3.ZERO)) h = Vec3.ZERO;
        Vec3 v = new Vec3(0, step.y, 0);
        boolean blockedY = !flightClear(world, p, v, h);
        if (blockedY) v = Vec3.ZERO;
        Vec3 delta = h.add(v); move(MoverType.SELF, delta); setDeltaMovement(delta); resetFallDistance();
        if (step.y <= 0 && (onGround() || blockedY && !world.noBlockCollision(this, getBoundingBox().move(0, -.18, 0)))) {
            entityData.set(FLIGHT, false); setDeltaMovement(delta.x * .3, 0, delta.z * .3);
            if (p instanceof ServerPlayer pilot && departure != null
                    && position().subtract(departure).horizontalDistanceSqr() >= 16 * 16 && !isInWater()) {
                dev.mcharry.arcana.nature.FieldLessons.complete(pilot, "hippogriff");
            }
            departure = null;
        }
    }
    private boolean flightClear(ServerLevel world, Player p, Vec3 step, Vec3 offset) {
        return clear(world, this, getBoundingBox().move(offset).expandTowards(step))
                && (p == null || clear(world, p, riderBox(p).move(offset).expandTowards(step)));
    }
    @Override public boolean causeFallDamage(double distance, float multiplier, DamageSource damage) { return false; }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out); out.store("CourteousGuests", UUIDUtil.CODEC.listOf(), List.copyOf(trusted));
        out.putBoolean("Wingborne", flying());
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in); trusted.clear();
        in.read("CourteousGuests", UUIDUtil.CODEC.listOf()).ifPresent(list -> list.stream().limit(16).forEach(trusted::add));
        entityData.set(FLIGHT, in.getBooleanOr("Wingborne", false)); endGreeting(); distrust = 0;
    }
}
