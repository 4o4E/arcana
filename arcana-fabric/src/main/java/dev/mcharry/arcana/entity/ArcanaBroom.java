package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.item.ArcanaItems;
import java.util.Comparator;
import java.util.UUID;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MoverType;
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
        mover.accept(passenger, getX(), getY() + .29, getZ());
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity rider) {
        for (double offset : new double[]{.85, -.85}) {
            Vec3 side = position().add(Vec3.directionFromRotation(0, getYRot() + 90).scale(offset));
            if (level().noCollision(rider, rider.getBoundingBox().move(side.subtract(rider.position())))) return side;
        }
        return position().add(0, .40, 0);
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
        double speed = Math.clamp(.63 * ArcanaItems.broomSpeed(stack()), .10, 1.6);
        velocity = velocity.lerp(wish.scale(speed), .36);
        if (velocity.lengthSqr() < 1e-5) velocity = Vec3.ZERO;
        int steps = Math.max(1, Math.max(Mth.ceil(velocity.length() / .15), Mth.ceil(Math.abs(yaw - getYRot()) / 8)));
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

    private boolean fits(LivingEntity rider, Vec3 pos, float yaw) {
        Vec3 longAxis = Vec3.directionFromRotation(0, yaw);
        for (double offset : new double[]{-.83, -.51, -.19, .13, .45, .77}) {
            Vec3 sample = pos.add(longAxis.scale(offset));
            if (!level().hasChunkAt(BlockPos.containing(sample))) return false;
            if (!level().noCollision(this, new AABB(sample.x - .19, sample.y, sample.z - .19,
                    sample.x + .19, sample.y + .22, sample.z + .19))) return false;
        }
        if (rider == null) return true;
        Vec3 feet = pos.add(0, .29, 0);
        return level().noCollision(rider, rider.getBoundingBox().move(feet.subtract(rider.position())));
    }
}
