package dev.mcharry.arcana.beast.aerie;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import java.util.UUID;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.network.syncher.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.*;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.*;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.*;

/** One vanilla passenger tree (horse -> coach -> traveller) saves and unloads together.
 * The shafts keep a fixed orientation; the coach backs up on the return leg. */
public final class ThestralCarriage extends Entity {
    static final ResourceKey<EntityType<?>> KEY = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("thestral_carriage"));
    public static final EntityType<ThestralCarriage> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, KEY,
            EntityType.Builder.of(ThestralCarriage::new, MobCategory.MISC).sized(1.64f, 1.42f)
                    .clientTrackingRange(12).updateInterval(1).noLootTable().build(KEY));
    private static final EntityDataAccessor<Float> HEADING = SynchedEntityData.defineId(ThestralCarriage.class, EntityDataSerializers.FLOAT);
    static void register() {} // Load TYPE during common initialization.
    private Vec3 start;
    private BlockPos station;
    private UUID owner;
    private boolean reverse;

    private ThestralCarriage(EntityType<? extends ThestralCarriage> type, Level level) {
        super(type, level); setNoGravity(true);
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { b.define(HEADING, 0f); }
    public float heading() { return entityData.get(HEADING); }
    Vec3 shafts() { return Vec3.directionFromRotation(0, heading()).scale(2); }
    private Vec3 end() { return Vec3.atBottomCenterOf(station.above()); }
    private Vec3 target() { return reverse ? start : end(); }
    @Override public boolean isPickable() { return isAlive(); }
    @Override public boolean hurtServer(ServerLevel w, DamageSource source, float damage) { return false; }
    @Override protected boolean canAddPassenger(Entity e) { return e instanceof Player && !isVehicle(); }
    @Override protected void positionRider(Entity rider, MoveFunction move) { move.accept(rider, getX(), getY()+.79, getZ()); }
    @Override public Vec3 getDismountLocationForPassenger(LivingEntity rider) { return position(); }

    static boolean hitch(ServerLevel w, AerieBeast horse, Player p, ItemStack compass) {
        var tracker = compass.get(DataComponents.LODESTONE_TRACKER);
        var mark = tracker == null ? null : tracker.target().orElse(null);
        if (mark == null || !mark.dimension().equals(w.dimension()) || horse.isVehicle() || horse.isPassenger()) return false;
        var cart = TYPE.create(w, EntitySpawnReason.SPAWN_ITEM_USE);
        if (cart == null) return false;
        cart.station = mark.pos();
        Vec3 aim = cart.end().subtract(horse.position());
        if (Math.abs(aim.y) > .001 || aim.lengthSqr() < 16 || aim.lengthSqr() > 48*48) return false;
        float yaw = (float)Math.toDegrees(Math.atan2(-aim.x, aim.z));
        cart.entityData.set(HEADING, yaw);
        cart.start = horse.position().subtract(cart.shafts());
        cart.owner = p.getUUID();
        cart.snapTo(cart.start, yaw, 0);
        if (!cart.routeClear(w, horse) || !w.mayInteract(p, cart.station) || !w.addFreshEntity(cart)) return false;
        if (!cart.startRiding(horse, false, false)) { cart.discard(); return false; }
        horse.setDeltaMovement(Vec3.ZERO);
        horse.positionRider(cart);
        horse.playSound(SoundEvents.HORSE_SADDLE.value(), .8f, 1);
        return true;
    }

    private boolean stationReady(ServerLevel w) {
        return station != null && start != null && start.distanceToSqr(end()) <= 51*51 && w.hasChunkAt(station)
                && w.getBlockState(station).is(Blocks.LODESTONE);
    }
    private boolean routeClear(ServerLevel w, AerieBeast horse) {
        if (!stationReady(w)) return false;
        Vec3 from = horse.position().subtract(shafts());
        Vec3 diff = target().subtract(from);
        if (diff.lengthSqr() > 51*51 || Math.abs(diff.y) > .001) return false;
        int steps = Math.max(1, (int)Math.ceil(diff.length()*2));
        Vec3 delta = diff.scale(1d/steps);
        for (int i=0; i<steps; i++) if (!clear(w, horse, from.add(delta.scale(i)), delta)) return false;
        return true;
    }
    private boolean clear(ServerLevel w, AerieBeast horse, Vec3 from, Vec3 motion) {
        // Include both shafts and the standing rider, not only the horse's destination block.
        AABB swept = new AABB(from, from.add(shafts())).inflate(.93,0,.93).expandTowards(0,2.85,0).expandTowards(motion);
        if (!AerieBeast.clear(w, horse, swept)) return false;
        BlockPos min = BlockPos.containing(swept.minX, swept.minY, swept.minZ);
        BlockPos max = BlockPos.containing(swept.maxX, swept.maxY, swept.maxZ);
        for (BlockPos pos : BlockPos.betweenClosed(min,max)) {
            var state = w.getBlockState(pos);
            if (!state.isAir()) return false;
            if (pos.getY() != min.getY()) continue;
            var floor = w.getBlockState(pos.below());
            if (!floor.isFaceSturdy(w,pos.below(),Direction.UP) || !floor.getFluidState().isEmpty()
                    || floor.is(Blocks.MAGMA_BLOCK) || floor.is(Blocks.CACTUS) || floor.is(Blocks.CAMPFIRE)
                    || floor.is(Blocks.SOUL_CAMPFIRE) || floor.is(Blocks.POWDER_SNOW)) return false;
        }
        return true;
    }
    @Override public InteractionResult interact(Player p, InteractionHand hand, Vec3 hit) {
        if (p.isSpectator() || !p.isAlive() || isVehicle() || !(getVehicle() instanceof AerieBeast horse)) return InteractionResult.PASS;
        if (SpellEffects.restrained(p) || SpellEffects.restrained(horse) || horse.isNoAi()) return InteractionResult.FAIL;
        ItemStack held = p.getItemInHand(hand);
        if (!held.isEmpty() && !held.is(Items.SHEARS)) return InteractionResult.PASS;
        if (!(level() instanceof ServerLevel w)) return InteractionResult.SUCCESS;
        if (held.is(Items.SHEARS)) {
            if (!p.getUUID().equals(owner) && !p.isCreative()) return InteractionResult.FAIL;
            discard(); AerieBeast.hint(p,"unhitch");
        } else if (p.isPassenger() || !routeClear(w,horse)) AerieBeast.hint(p,"blocked");
        else if (p.startRiding(this,false,false)) AerieBeast.hint(p,"board");
        return InteractionResult.SUCCESS;
    }
    void drive(ServerLevel w, AerieBeast horse) {
        horse.setYRot(heading()); horse.setYBodyRot(heading()); horse.setYHeadRot(heading());
        horse.setDeltaMovement(Vec3.ZERO);
        if (!(getFirstPassenger() instanceof ServerPlayer rider)) return;
        Vec3 here = horse.position().subtract(shafts());
        Vec3 diff = stationReady(w) ? target().subtract(here) : null;
        Vec3 motion = diff == null ? Vec3.ZERO : diff.normalize().scale(Math.min(.23, diff.length()));
        if (diff == null || diff.lengthSqr() > 51*51 || Math.abs(diff.y) > .001 || SpellEffects.restrained(rider)
                || !clear(w, horse, here, motion)) {
            AerieBeast.hint(rider,"blocked"); ejectPassengers(); return;
        }
        horse.move(MoverType.SELF, motion);
        horse.positionRider(this); positionRider(rider);
        rider.resetFallDistance();
        if (position().distanceToSqr(target()) < .0001) {
            reverse = !reverse; ejectPassengers(); AerieBeast.hint(rider,"arrived");
            FieldLessons.complete(rider,horse.kind.id);
        }
    }
    @Override public void tick() {
        super.tick();
        if (!level().isClientSide() && (!(getVehicle() instanceof AerieBeast horse) || !horse.isAlive()
                || horse.kind != AerieBeasts.Kind.THESTRAL || station == null || start == null)) discard();
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        if (owner != null) out.store("Coachman",UUIDUtil.CODEC,owner);
        if (station != null) out.store("Station",BlockPos.CODEC,station);
        if (start != null) out.store("Origin",Vec3.CODEC,start);
        out.putFloat("Heading",heading()); out.putBoolean("Reverse",reverse);
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        owner = in.read("Coachman",UUIDUtil.CODEC).orElse(null);
        station = in.read("Station",BlockPos.CODEC).orElse(null);
        start = in.read("Origin",Vec3.CODEC).orElse(null);
        entityData.set(HEADING,in.getFloatOr("Heading",0)); reverse = in.getBooleanOr("Reverse",false);
    }
}
