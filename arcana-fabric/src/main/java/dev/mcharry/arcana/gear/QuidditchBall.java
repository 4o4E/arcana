package dev.mcharry.arcana.gear;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.entity.ArcanaBroom;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LinearInterpolationHandler;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The saved item supplies both the behavior and the client model for this ball. */
public final class QuidditchBall extends Entity {
    private static final EntityDataAccessor<ItemStack> STACK = SynchedEntityData.defineId(QuidditchBall.class, EntityDataSerializers.ITEM_STACK);
    private static final double LEASH_SQR = 26 * 26;
    private static final double EPSILON = 1e-6;
    private Vec3 home;
    private UUID thrower;
    private int hitCooldown;

    enum Kind {
        QUAFFLE(.80f), BLUDGER(.68f), SNITCH(.42f);

        final float size;
        final EntityDimensions dimensions;

        Kind(float size) {
            this.size = size;
            dimensions = EntityDimensions.fixed(size, size);
        }

        static Kind of(ItemStack stack) {
            if (stack.isEmpty()) return null;
            var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (!Arcana.MOD_ID.equals(id.getNamespace())) return null;
            return switch (id.getPath()) {
                case "quaffle" -> QUAFFLE;
                case "bludger" -> BLUDGER;
                case "golden_snitch" -> SNITCH;
                default -> null;
            };
        }
    }

    public QuidditchBall(EntityType<? extends QuidditchBall> type, Level level) {
        super(type, level);
        setNoGravity(true);
    }

    void launch(ItemStack stack, Vec3 position, Vec3 motion, Player player) {
        entityData.set(STACK, stack);
        snapTo(position);
        home = position;
        thrower = player.getUUID();
        setDeltaMovement(motion);
    }

    public ItemStack stack() { return entityData.get(STACK); }

    Kind kind() { return Kind.of(stack()); }

    public boolean isSnitch() { return kind() == Kind.SNITCH; }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(STACK, ItemStack.EMPTY); }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (STACK.equals(key)) refreshDimensions();
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        Kind kind = kind();
        return kind == null ? super.getDimensions(pose) : kind.dimensions;
    }

    @Override
    protected InterpolationHandler createInterpolationHandler() { return LinearInterpolationHandler.create(this, 1); }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        var saved = input.read("Ball", ItemStack.CODEC).orElse(ItemStack.EMPTY);
        if (Kind.of(saved) != null) entityData.set(STACK, saved.copyWithCount(1));
        home = input.read("Home", Vec3.CODEC).orElse(position());
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        if (!stack().isEmpty()) output.store("Ball", ItemStack.CODEC, stack());
        if (home != null) output.store("Home", Vec3.CODEC, home);
    }

    @Override
    public boolean isPickable() { return isAlive() && !stack().isEmpty(); }

    @Override
    public boolean canUsePortal(boolean allowPassengers) { return false; }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource damage, float amount) { return false; }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
        if (!Quidditch.canUse(player, hand) || !isPickable()) return InteractionResult.PASS;
        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.SUCCESS;
        if (!canTake(serverPlayer)) return InteractionResult.FAIL;
        if (Kind.of(player.getMainHandItem()) == Kind.QUAFFLE) return Quidditch.release(player, hand);

        switch (kind()) {
            case QUAFFLE -> {
                if (!player.getMainHandItem().isEmpty()) {
                    Quidditch.notice(serverPlayer, "需要主手空着才能接住鬼飞球");
                    return InteractionResult.FAIL;
                }
                player.setItemInHand(hand, stack().copy());
                discard();
                Quidditch.notice(serverPlayer, "持球中 · 右键抛球 · 丢弃键放下");
            }
            case BLUDGER -> Quidditch.notice(serverPlayer, "Shift + 左键收起游走球");
            case SNITCH -> {
                if (!recover(serverPlayer)) return InteractionResult.FAIL;
                Quidditch.notice(serverPlayer, "你抓到了金色飞贼！");
            }
        }
        return InteractionResult.SUCCESS_SERVER;
    }

    boolean recover(ServerPlayer player) {
        if (!canTake(player)) return false;
        if (player.getInventory().getFreeSlot() < 0 || !player.getInventory().add(stack().copy())) {
            Quidditch.notice(player, "背包已满");
            return false;
        }
        discard();
        return true;
    }

    private boolean canTake(ServerPlayer player) {
        return isPickable() && player.level() == level() && player.isAlive() && !player.isSpectator()
                && (tickCount >= 6 || !player.getUUID().equals(thrower)) && player.isWithinEntityInteractionRange(this, .5)
                && clearRay(player.getEyePosition(), getBoundingBox().getCenter());
    }

    private boolean clearRay(Vec3 from, Vec3 to) {
        return level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
                .getType() == HitResult.Type.MISS;
    }

    boolean traversable(AABB box) {
        return box.minY >= level().getMinY() && box.maxY <= level().getMaxY() + 1
                && level().getWorldBorder().isWithinBounds(box)
                && level().hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ),
                        BlockPos.containing(box.maxX, box.maxY, box.maxZ));
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel level) || isRemoved()) return;
        Kind kind = kind();
        if (kind == null) { discard(); return; }
        if (home == null) home = position();
        if (hitCooldown > 0) hitCooldown--;

        Vec3 start = getBoundingBox().getCenter();
        ServerPlayer target = kind == Kind.QUAFFLE ? null : nearest(level, start, kind);
        Vec3 velocity = getDeltaMovement();
        if (kind == Kind.QUAFFLE) {
            velocity = new Vec3(velocity.x * .978, Math.max(-.9, velocity.y * .978 - .045), velocity.z * .978);
        } else {
            velocity = steer(kind, start, velocity, target);
        }
        Vec3 before = position();
        boolean canMove = traversable(getBoundingBox().expandTowards(velocity));
        if (canMove) move(MoverType.SELF, velocity);
        Vec3 moved = position().subtract(before);
        Vec3 nextVelocity = rebound(kind, velocity, moved);
        if (kind == Kind.BLUDGER && hitCooldown == 0 && target != null && hitRider(start, start.add(moved), target)) {
            hitCooldown = 25;
            knockOff(level, target);
            nextVelocity = new Vec3(-velocity.x * .58, .32, -velocity.z * .58);
        }
        setDeltaMovement(nextVelocity);
    }

    private ServerPlayer nearest(ServerLevel level, Vec3 center, Kind kind) {
        ServerPlayer nearest = null;
        double best = kind == Kind.SNITCH ? 14 * 14 : 27 * 27;
        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator() || player.isSleeping()
                    || kind == Kind.BLUDGER && !(player.getVehicle() instanceof ArcanaBroom)) continue;
            double distance = player.getBoundingBox().getCenter().distanceToSqr(center);
            if (distance < best) {
                best = distance;
                nearest = player;
            }
        }
        return nearest;
    }

    private Vec3 steer(Kind kind, Vec3 center, Vec3 velocity, ServerPlayer target) {
        boolean snitch = kind == Kind.SNITCH;
        double phase = level().getGameTime() * (snitch ? .095 : .046) + (getUUID().getLeastSignificantBits() & 255);
        Vec3 desired;
        if (target == null || position().distanceToSqr(home) > LEASH_SQR) {
            desired = home.add(Math.cos(phase) * 7, 2 + Math.sin(phase * .77) * 2.1, Math.sin(phase) * 7).subtract(center);
        } else {
            Vec3 toTarget = target.getBoundingBox().getCenter().subtract(center);
            desired = snitch ? toTarget.scale(-1).add(Math.cos(phase * 2.1) * 1.7,
                    Math.sin(phase * 2.8) * 1.4, Math.sin(phase * 2.1) * 1.7) : toTarget;
        }
        Vec3 next = velocity.scale(snitch ? .66 : .77).add(desired.normalize().scale(snitch ? .52 : .18));
        double max = snitch ? 1.19 : .82;
        return next.lengthSqr() > max * max ? next.normalize().scale(max) : next;
    }

    private static Vec3 rebound(Kind kind, Vec3 velocity, Vec3 moved) {
        boolean hitX = Math.abs(velocity.x - moved.x) > EPSILON;
        boolean hitY = Math.abs(velocity.y - moved.y) > EPSILON;
        boolean hitZ = Math.abs(velocity.z - moved.z) > EPSILON;
        if (kind != Kind.QUAFFLE) return new Vec3(hitX ? -velocity.x * .62 : velocity.x,
                hitY ? -velocity.y * .62 : velocity.y, hitZ ? -velocity.z * .62 : velocity.z);
        double groundDrag = hitY && velocity.y < 0 ? .62 : 1;
        double x = (hitX ? -velocity.x * .37 : velocity.x) * groundDrag;
        double y = hitY ? (Math.abs(velocity.y) > .24 ? -velocity.y * .43 : 0) : velocity.y;
        double z = (hitZ ? -velocity.z * .37 : velocity.z) * groundDrag;
        return new Vec3(Math.abs(x) < .002 ? 0 : x, y, Math.abs(z) < .002 ? 0 : z);
    }

    private boolean hitRider(Vec3 from, Vec3 to, ServerPlayer rider) {
        AABB reach = rider.getBoundingBox().inflate(Kind.BLUDGER.size * .5);
        Vec3 contact = reach.contains(from) ? from : reach.clip(from, to).orElse(null);
        return contact != null && clearRay(contact, rider.getBoundingBox().getCenter());
    }

    private void knockOff(ServerLevel level, ServerPlayer rider) {
        rider.stopRiding();
        var held = rider.getMainHandItem();
        if (Kind.of(held) == Kind.QUAFFLE) {
            var drop = new ItemEntity(level, rider.getX(), rider.getY() + .5, rider.getZ(), held.copyWithCount(1));
            drop.setPickUpDelay(30);
            if (level.addFreshEntity(drop)) held.shrink(1);
        }
        rider.hurtServer(level, level.damageSources().thrown(this, null), 4);
        Quidditch.notice(rider, "你被游走球撞下了扫帚");
    }
}
