package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.item.ArcanaItems;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.core.Registry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LinearInterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class ArcanaBroom extends Entity {
    public static final EntityType<ArcanaBroom> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("broom"),
            EntityType.Builder.of(ArcanaBroom::new, MobCategory.MISC).sized(.44f, .32f).fireImmune()
                    .clientTrackingRange(8).updateInterval(1)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("broom"))));
    private static final EntityDataAccessor<ItemStack> STACK = SynchedEntityData.defineId(ArcanaBroom.class, EntityDataSerializers.ITEM_STACK);
    private static final Identifier RACK = Arcana.id("broom_rack");
    // NONE item models at the renderer's +.09: center shaft tops at +.133 to +.147,
    // and the deepest Firebolt bristles reach -.041 relative to the entity origin.
    private static final double SEAT_Y = .15;
    private static final double MODEL_BOTTOM = -.05;
    private static final double SHAFT_SAMPLE_RADIUS = .205;
    private static final double[] SHAFT_SAMPLES = {-.93, -.63, -.33, -.03, .27, .57, .87};
    private static final double MOVE_STEP = .15;
    private static final float TURN_STEP = 8;
    private static final double MAX_SPEED = 1.6;
    private static final double MAX_PLAYBACK_DISTANCE_SQR = Mth.square(3 * MAX_SPEED + .01);
    private static final byte RECALL_SNAP = -1;
    private UUID owner;
    private BlockPos rack;
    private Vec3 velocity = Vec3.ZERO;

    public ArcanaBroom(EntityType<? extends ArcanaBroom> type, Level level) {
        super(type, level);
        setNoGravity(true);
    }

    public static void init() {
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            ItemStack stack = player.getItemInHand(hand);
            BlockPos block = hit.getBlockPos();
            boolean rack = isRack(level, block);
            boolean holdingBroom = ArcanaItems.isBroom(stack);
            if (player.isSpectator() || !holdingBroom && !(rack && stack.isEmpty() && hand == InteractionHand.MAIN_HAND)) {
                return InteractionResult.PASS;
            }
            if (!player.mayUseItemAt(block.relative(hit.getDirection()), hit.getDirection(), stack)) return InteractionResult.FAIL;
            if (!(level instanceof ServerLevel server)) return InteractionResult.SUCCESS;
            if (!server.mayInteract(player, block)) return InteractionResult.FAIL;
            ArcanaBroom stored = rack ? server.getEntitiesOfClass(ArcanaBroom.class, new AABB(block).inflate(2),
                    b -> block.equals(b.rack)).stream().findFirst().orElse(null) : null;
            if (!holdingBroom) {
                if (stored == null) return InteractionResult.PASS;
                if (!stored.ownedBy(player) && !player.isCreative()) return InteractionResult.FAIL;
                stored.retrieve(server, player);
                return InteractionResult.SUCCESS;
            }
            if (stored != null) return InteractionResult.FAIL;
            Vec3 pos = rack ? Vec3.atBottomCenterOf(block).add(0, 1.07, 0)
                    : hit.getLocation().add(Vec3.atLowerCornerOf(hit.getDirection().getUnitVec3i()).scale(.3));
            float yaw = rack ? Direction.getYRot(level.getBlockState(block).getValue(BlockStateProperties.HORIZONTAL_FACING)) : player.getYRot();
            ArcanaBroom broom = TYPE.create(server, EntitySpawnReason.SPAWN_ITEM_USE);
            if (broom == null) return InteractionResult.FAIL;
            broom.owner = player.getUUID();
            broom.rack = rack ? block.immutable() : null;
            broom.entityData.set(STACK, stack.copyWithCount(1));
            broom.snapTo(pos, yaw, 0);
            if (!broom.fits(null, pos, broom.getYRot()) || !server.addFreshEntity(broom)) return InteractionResult.FAIL;
            stack.consume(1, player);
            return InteractionResult.SUCCESS;
        });
    }

    public static boolean recall(ServerPlayer player) {
        ServerLevel level = player.level();
        Vec3 source = player.position();
        ArcanaBroom broom = level.getEntitiesOfClass(ArcanaBroom.class, new AABB(source, source).inflate(48),
                b -> b.ownedBy(player) && !b.isVehicle() && b.distanceToSqr(source) <= 48 * 48).stream()
                .min(Comparator.comparingDouble(b -> b.distanceToSqr(source))).orElse(null);
        if (broom == null) return false;
        Vec3 facing = Vec3.directionFromRotation(0, player.getYRot());
        for (Vec3 direction : new Vec3[]{facing, facing.yRot(Mth.HALF_PI), facing.yRot(-Mth.HALF_PI), facing.scale(-1)}) {
            Vec3 destination = source.add(direction.scale(1.65)).add(0, .27, 0);
            if (!broom.fits(null, destination, player.getYRot())) continue;
            broom.snapTo(destination, player.getYRot(), 0);
            broom.rack = null;
            broom.velocity = Vec3.ZERO;
            // Bundle the marker with a native teleport. The teleport packet does not change the
            // movement delta codec, whose next baseline still comes from the normal entity tracker.
            level.getChunkSource().sendToTrackingPlayers(broom, new ClientboundBundlePacket(List.of(
                    new ClientboundEntityEventPacket(broom, RECALL_SNAP),
                    ClientboundTeleportEntityPacket.teleport(broom.getId(), PositionMoveRotation.of(broom),
                            Set.of(), broom.onGround()))));
            return true;
        }
        return false;
    }

    public ItemStack stack() { return entityData.get(STACK); }

    private boolean ownedBy(Player player) { return player.getUUID().equals(owner); }

    private static boolean isRack(Level level, BlockPos pos) {
        return RACK.equals(BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()));
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(STACK, ItemStack.EMPTY); }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        owner = input.read("Owner", UUIDUtil.CODEC).orElse(null);
        rack = input.read("Rack", BlockPos.CODEC).orElse(null);
        entityData.set(STACK, input.read("Broom", ItemStack.CODEC).orElse(ItemStack.EMPTY));
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        if (owner != null) output.store("Owner", UUIDUtil.CODEC, owner);
        if (rack != null) output.store("Rack", BlockPos.CODEC, rack);
        if (!stack().isEmpty()) output.store("Broom", ItemStack.CODEC, stack());
    }

    @Override
    public boolean isPickable() { return isAlive(); }

    @Override
    protected boolean canAddPassenger(Entity passenger) { return rack == null && passenger instanceof Player && !isVehicle(); }

    @Override
    protected void positionRider(Entity passenger, MoveFunction mover) {
        Vec3 feet = riderFeet(position());
        mover.accept(passenger, feet.x, feet.y, feet.z);
    }

    static Vec3 riderFeet(Vec3 broomPosition) {
        return broomPosition.add(0, SEAT_Y, 0);
    }

    public double shaftTopRelativeToRiderFeet() {
        // All flying item models share the same center shaft except the curved Nimbus family.
        var itemId = BuiltInRegistries.ITEM.getKey(stack().getItem());
        double shaftTop = itemId.getPath().startsWith("nimbus_") ? .1465 : .1331875;
        return shaftTop - SEAT_Y;
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity rider) {
        for (double offset : new double[]{.85, -.85}) {
            Vec3 side = position().add(Vec3.directionFromRotation(0, getYRot() + 90).scale(offset));
            if (clear(rider, rider.getBoundingBox().move(side.subtract(rider.position())))) return side;
        }
        // The seat was already tested for headroom; stepping upward here can put a rider in a ceiling.
        return riderFeet(position());
    }

    @Override
    protected InterpolationHandler createInterpolationHandler() {
        return level().isClientSide() ? new RideInterpolation(this) : InterpolationHandler.NO_OP;
    }

    @Override
    public void snapTo(double x, double y, double z, float yaw, float pitch) {
        super.snapTo(x, y, z, yaw, pitch);
        getInterpolation().cancel();
        if (level().isClientSide()) {
            for (Entity passenger : getPassengers()) {
                positionRider(passenger);
                passenger.setOldPosAndRot();
            }
        }
    }

    @Override
    public void handleEntityEvent(byte event) {
        if (event == RECALL_SNAP && getInterpolation() instanceof RideInterpolation riding) {
            riding.cancel();
            riding.recallFrom = position();
        } else {
            super.handleEntityEvent(event);
        }
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
        if (hand != InteractionHand.MAIN_HAND || player.isSpectator() || isVehicle()) return InteractionResult.PASS;
        if (level().isClientSide()) return InteractionResult.SUCCESS;
        if (player.isShiftKeyDown()) {
            if (!ownedBy(player) && !player.isCreative()) return InteractionResult.FAIL;
            retrieve((ServerLevel) level(), player);
            return InteractionResult.SUCCESS;
        }
        if (!fits(player, position(), getYRot())) return InteractionResult.FAIL;
        return player.startRiding(this) ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource damage, float amount) {
        if (!(damage.getEntity() instanceof Player player) || (!ownedBy(player) && !player.isCreative()) || isVehicle()) return false;
        retrieve(level, player);
        return true;
    }

    private void retrieve(ServerLevel level, Player player) {
        ItemStack returned = stack().copy();
        if (!returned.isEmpty() && !player.getInventory().add(returned)) spawnAtLocation(level, returned);
        discard();
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel)) return;
        if (stack().isEmpty()) { discard(); return; }
        if (rack != null && level().hasChunkAt(rack) && !isRack(level(), rack)) rack = null;
        if (!(getFirstPassenger() instanceof ServerPlayer rider)) {
            velocity = Vec3.ZERO;
            return;
        }
        var input = rider.getLastClientInput();
        float yaw = getYRot() + Mth.clamp(Mth.wrapDegrees(rider.getYRot() - getYRot()), -37, 37);
        double forward = (input.forward() ? 1 : 0) - (input.backward() ? .55 : 0);
        double strafe = (input.left() ? .60 : 0) - (input.right() ? .60 : 0);
        Vec3 wish = Vec3.directionFromRotation(Mth.clamp(rider.getXRot(), -60, 60), yaw).scale(forward)
                .add(Vec3.directionFromRotation(0, yaw - 90).scale(strafe)).add(0, input.jump() ? .7 : 0, 0);
        if (wish.lengthSqr() > 1) wish = wish.normalize();
        double speed = Math.clamp(.63 * ArcanaItems.broomSpeed(stack()), .10, MAX_SPEED);
        velocity = velocity.lerp(wish.scale(speed), .36);
        if (velocity.lengthSqr() < 1e-5) velocity = Vec3.ZERO;
        int steps = flightSteps(velocity.length(), yaw - getYRot());
        Vec3 step = velocity.scale(1d / steps);
        float turn = (yaw - getYRot()) / steps;
        for (int i = 0; i < steps; i++) {
            Vec3 next = position().add(step);
            float turnTo = getYRot() + turn;
            if (!fits(rider, next, turnTo)) { velocity = Vec3.ZERO; break; }
            move(MoverType.SELF, step);
            setYRot(turnTo);
        }
        rider.fallDistance = 0;
    }

    private static int flightSteps(double distance, float turn) {
        return Math.max(1, Math.max(Mth.ceil(distance / MOVE_STEP), Mth.ceil(Math.abs(turn) / TURN_STEP)));
    }

    boolean fits(LivingEntity rider, Vec3 pos, float yaw) {
        Vec3 longAxis = Vec3.directionFromRotation(0, yaw);
        for (double offset : SHAFT_SAMPLES) {
            Vec3 sample = pos.add(longAxis.scale(offset));
            double r = SHAFT_SAMPLE_RADIUS;
            if (!clear(this, new AABB(sample.x - r, sample.y + MODEL_BOTTOM, sample.z - r,
                    sample.x + r, sample.y + .22, sample.z + r))) return false;
        }
        return rider == null || clear(rider, rider.getBoundingBox().move(riderFeet(pos).subtract(rider.position())));
    }

    private boolean clear(Entity entity, AABB box) {
        Level world = level();
        return box.minY >= world.getMinY() && box.maxY <= world.getMaxY() + 1
                && world.getWorldBorder().isWithinBounds(box)
                && world.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ),
                        BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                // Replicated entities are not in lockstep with the broom; the client only guards
                // world geometry. The server remains the authority for entity collisions.
                && (world.isClientSide() ? world.noBlockCollision(entity, box) : world.noCollision(entity, box));
    }

    boolean canReplayFlight(LivingEntity rider, Vec3 target, float targetYaw) {
        Vec3 from = position();
        float yaw = getYRot();
        float turn = Mth.wrapDegrees(targetYaw - yaw);
        // The rider and camera render between these same endpoints. Check the chord, not just
        // the destination, when multiple tracked updates arrive before the next client tick.
        double distanceSqr = from.distanceToSqr(target);
        if (distanceSqr > MAX_PLAYBACK_DISTANCE_SQR) return false;
        int steps = flightSteps(Math.sqrt(distanceSqr), turn);
        for (int i = 1; i <= steps; i++) {
            double fraction = (double) i / steps;
            if (!fits(rider, from.lerp(target, fraction), yaw + turn * (float) fraction)) return false;
        }
        return true;
    }

    private static final class RideInterpolation implements InterpolationHandler {
        private static final int SAVED_TARGETS = 4;
        private static final int REBASE_AFTER_BLOCKED_TICKS = 8;
        private final ArcanaBroom broom;
        private final InterpolationHandler linear;
        private final List<PositionAndRotation> waypoints = new ArrayList<>(SAVED_TARGETS);
        private PositionAndRotation scheduledFrom;
        private Vec3 recallFrom;
        private int blockedTicks;

        RideInterpolation(ArcanaBroom broom) {
            this.broom = broom;
            linear = LinearInterpolationHandler.create(broom, 1);
        }

        @Override
        public PositionAndRotation target() { return linear.target(); }

        @Override
        public boolean interpolateTo(PositionPath path, float yaw, float pitch, boolean hasRotation) {
            if (path != null && broom.position().equals(recallFrom)) {
                broom.snapTo(path.endPosition(), hasRotation ? yaw : broom.getYRot(), hasRotation ? pitch : broom.getXRot());
                return true;
            }
            recallFrom = null;
            PositionAndRotation previous = linear.hasActiveInterpolation() ? linear.target().immutable() : null;
            schedule(path, yaw, pitch, hasRotation);
            PositionAndRotation next = linear.target();
            if (previous != null && !previous.is(next.position(), next.yRot(), next.xRot())) {
                if (waypoints.size() == SAVED_TARGETS) waypoints.removeFirst();
                waypoints.add(previous);
            }
            return true;
        }

        private void schedule(PositionPath path, float yaw, float pitch, boolean hasRotation) {
            scheduledFrom = PositionAndRotation.of(broom.position(), broom.getYRot(), broom.getXRot());
            linear.interpolateTo(path, yaw, pitch, hasRotation);
        }

        private void schedule(PositionAndRotation destination) {
            schedule(PositionPath.of(destination.position()), destination.yRot(), destination.xRot(), true);
        }

        @Override
        public void interpolate() {
            recallFrom = null; // The recall marker only belongs to the teleport in its own bundle.
            if (!linear.hasActiveInterpolation()) return;
            if (!scheduledFrom.is(broom.position(), broom.getYRot(), broom.getXRot())) {
                cancel(); // Native hard position change outside the interpolation handler.
                return;
            }
            PositionAndRotation destination = linear.target();
            LivingEntity rider = broom.getFirstPassenger() instanceof LivingEntity living ? living : null;
            if (broom.canReplayFlight(rider, destination.position(), destination.yRot())) {
                linear.interpolate();
                waypoints.clear();
                blockedTicks = 0;
                return;
            }
            // Packet bursts can hide a safe turn behind an unsafe straight chord. Replay the
            // newest reachable authoritative waypoint, then try the remainder next tick.
            for (int i = waypoints.size() - 1; i >= 0; i--) {
                PositionAndRotation waypoint = waypoints.get(i);
                if (!broom.canReplayFlight(rider, waypoint.position(), waypoint.yRot())) continue;
                PositionAndRotation latest = destination.immutable();
                waypoints.subList(0, i + 1).clear();
                schedule(waypoint);
                linear.interpolate();
                schedule(latest);
                blockedTicks = 0;
                return;
            }
            // Only a distant or sustained discontinuity may rebase; it has no swept render
            // segment and cannot land in a wall, a low ceiling, or an unloaded chunk.
            blockedTicks = Math.min(blockedTicks + 1, REBASE_AFTER_BLOCKED_TICKS);
            double distanceSqr = broom.position().distanceToSqr(destination.position());
            if ((distanceSqr > MAX_PLAYBACK_DISTANCE_SQR
                    || blockedTicks >= REBASE_AFTER_BLOCKED_TICKS && distanceSqr > .25 * .25)
                    && broom.fits(rider, destination.position(), destination.yRot())) {
                broom.snapTo(destination.position(), destination.yRot(), destination.xRot());
            }
        }

        @Override
        public void applyPredictedMovement(Vec3 movement) { /* This entity has no client movement. */ }

        @Override
        public boolean hasActiveInterpolation() { return linear.hasActiveInterpolation(); }

        @Override
        public void cancel() {
            linear.cancel();
            waypoints.clear();
            scheduledFrom = null;
            recallFrom = null;
            blockedTicks = 0;
        }
    }
}
