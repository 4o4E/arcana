package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.combat.Combat;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

public final class Dementor extends Monster {
    public static final EntityType<Dementor> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("dementor"),
            EntityType.Builder.of(Dementor::new, MobCategory.MONSTER).sized(.8f, 2.75f).eyeHeight(2.35f)
                    .clientTrackingRange(10).updateInterval(2).noLootTable()
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("dementor"))));
    private static final ResourceKey<Item> EGG_KEY = ResourceKey.create(Registries.ITEM, Arcana.id("dementor_spawn_egg"));
    public static final Item SPAWN_EGG = Registry.register(BuiltInRegistries.ITEM, EGG_KEY, new SpawnEggItem(
            new Item.Properties().setId(EGG_KEY).component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(TYPE, new CompoundTag()))));

    private ServerPlayer prey;
    private int kissTicks;
    private long fearUntil;
    private Vec3 repelFrom = Vec3.ZERO;
    private Vec3 drift = Vec3.ZERO;
    private Vec3 banishedAt;
    private long banishedUntil;
    private static final double BANISH_TRAVEL = 12;
    private static final double HUNT_RADIUS = 24;
    private static final byte REPEL_FLASH = 110;
    public static final int FLASH_TICKS = 16;
    private int flashStart = -FLASH_TICKS;

    public Dementor(EntityType<? extends Dementor> type, Level level) {
        super(type, level);
        setNoGravity(true);
        xpReward = 8;
    }

    public static void init() {
        FabricDefaultAttributeRegistry.register(TYPE, createMonsterAttributes().add(Attributes.MAX_HEALTH, 32)
                .add(Attributes.ARMOR, 2).add(Attributes.FOLLOW_RANGE, HUNT_RADIUS));
    }

    public void repel(Vec3 origin, int ticks) {
        long next = level().getGameTime() + ticks;
        if (isBanished() || next < fearUntil) return;
        beginFlight(origin, next, !isRepelled());
    }

    public void banish(Vec3 origin) {
        if (isBanished() || !(level() instanceof ServerLevel world)) return;
        banishedAt = position();
        banishedUntil = world.getGameTime() + 100;
        beginFlight(origin, banishedUntil, true);
    }

    private void beginFlight(Vec3 origin, long until, boolean flash) {
        if (flash && level() instanceof ServerLevel world) {
            playSound(SoundEvents.PHANTOM_HURT, .65f, .55f);
            world.broadcastEntityEvent(this, REPEL_FLASH);
            Vec3 away = position().subtract(origin).multiply(1, 0, 1).normalize();
            drift = away.scale(.47).add(0, .095, 0);
            world.sendParticles(ParticleTypes.END_ROD, getX(), getY() + 1.28, getZ(), 12, .24, .49, .24, .095);
        }
        fearUntil = until;
        repelFrom = origin;
        prey = null;
        kissTicks = 0;
        setTarget(null);
    }

    public boolean isRepelled() { return level().getGameTime() < fearUntil; }
    public boolean isBanished() { return banishedAt != null; }
    public boolean emitsDread() { return isAlive() && !isNoAi() && !isRepelled() && !isBanished(); }

    public float flashAge(float partialTick) { return tickCount - flashStart + partialTick; }

    @Override
    public void handleEntityEvent(byte event) {
        if (event == REPEL_FLASH) flashStart = tickCount;
        else super.handleEntityEvent(event);
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel world) || !isAlive()) return;
        if (isBanished() && (world.getGameTime() >= banishedUntil || position().distanceToSqr(banishedAt) >= BANISH_TRAVEL * BANISH_TRAVEL)) {
            world.sendParticles(ParticleTypes.POOF, getX(), getY() + 1.1, getZ(), 7, .28, .48, .28, .025);
            world.sendParticles(ParticleTypes.END_ROD, getX(), getY() + 1.1, getZ(), 7, .22, .36, .22, .035);
            discard();
            return;
        }
        if (isNoAi()) return;
        if ((tickCount & 3) == 0) {
            world.sendParticles(ParticleTypes.SMOKE, getX(), getY() + .5, getZ(), 3, .34, .38, .34, .025);
        }
        if (isRepelled()) {
            Vec3 away = position().subtract(repelFrom).multiply(1, 0, 1).normalize();
            steer(world, (away.lengthSqr() < .01 ? getLookAngle() : away).add(0, .12, 0), isBanished() ? .44 : .34);
            return;
        }
        if (prey != null && (!canHunt(prey) || distanceToSqr(prey) > HUNT_RADIUS * HUNT_RADIUS)) prey = null;
        if (tickCount % 10 == 0) {
            ServerPlayer next = null;
            double best = HUNT_RADIUS * HUNT_RADIUS;
            for (ServerPlayer player : world.players()) {
                double distance = distanceToSqr(player);
                if (distance < best && canHunt(player) && hasLineOfSight(player)) {
                    next = player;
                    best = distance;
                }
            }
            if (next != prey) kissTicks = 0;
            prey = next;
            setTarget(prey);
        }
        if (prey != null) {
            Vec3 offset = prey.position().add(0, .25, 0).subtract(position());
            double distance = offset.length();
            boolean reach = distance < 2.05 && hasLineOfSight(prey);
            steer(world, offset, reach ? .035 : .16);
            if (reach && ++kissTicks >= 35) {
                if (prey.hurtServer(world, world.damageSources().indirectMagic(this, this), 6)) {
                    Combat.drainMana(prey, 12);
                    playSound(SoundEvents.PHANTOM_BITE, .8f, .55f);
                }
                kissTicks = 0;
            } else if (!reach) kissTicks = 0;
        } else {
            kissTicks = 0;
            steer(world, Vec3.ZERO, 0);
        }
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (isBanished()) {
            output.store("ArcanaBanishStart", Vec3.CODEC, banishedAt);
            output.store("ArcanaBanishCenter", Vec3.CODEC, repelFrom);
            output.putLong("ArcanaBanishUntil", banishedUntil);
        }
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        banishedAt = input.read("ArcanaBanishStart", Vec3.CODEC).orElse(null);
        if (isBanished()) {
            repelFrom = input.read("ArcanaBanishCenter", Vec3.CODEC).orElse(banishedAt);
            fearUntil = banishedUntil = input.getLongOr("ArcanaBanishUntil", 0);
        }
    }

    private boolean canHunt(ServerPlayer player) {
        return player.level() == level() && player.isAlive() && !player.isSpectator() && !player.isCreative()
                && !player.hasDisconnected();
    }

    private void steer(ServerLevel world, Vec3 direction, double speed) {
        drift = drift.lerp(direction.normalize().scale(speed), .24);
        Vec3 step = drift.add(0, .018 * Math.sin(tickCount * .18), 0);
        if (!world.hasChunkAt(BlockPos.containing(position().add(step)))) return;
        move(MoverType.SELF, step);
        if (horizontalCollision) drift = drift.scale(.4).add(0, .12, 0);
        if (direction.horizontalDistanceSqr() > .02) {
            float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
            setYRot(yaw);
            setYBodyRot(yaw);
            setYHeadRot(yaw);
        }
    }
}
