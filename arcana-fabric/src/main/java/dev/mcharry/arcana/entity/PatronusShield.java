package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** An upper hemisphere. The shell crosses the same radii on the server and in the renderer. */
public final class PatronusShield extends Entity {
    public static final int MIN_RANK = 15;
    public static final int PULSE_TICKS = 40;
    public static final double MANA_COST = 8;
    private static final float EXPANSION_TICKS = 33;
    private static final double CONTACT_MARGIN = 1.15;

    public static final EntityType<PatronusShield> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("patronus_shield"),
            EntityType.Builder.of(PatronusShield::new, MobCategory.MISC).sized(.12f, .12f).noSave().noSummon()
                    .clientTrackingRange(12).updateInterval(1)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("patronus_shield"))));
    private static final EntityDataAccessor<Integer> RANGE = SynchedEntityData.defineId(PatronusShield.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> PHOENIX = SynchedEntityData.defineId(PatronusShield.class, EntityDataSerializers.BOOLEAN);
    private ServerPlayer owner;

    private PatronusShield(EntityType<? extends PatronusShield> type, Level level) {
        super(type, level);
        setNoGravity(true);
        noPhysics = true;
    }

    public static void init() {}
    public static boolean roll(int rank, RandomSource random) { return rank >= MIN_RANK && random.nextBoolean(); }
    public static int rangeForRank(int rank) { return 25 + 5 * (Math.clamp(rank, MIN_RANK, 20) - MIN_RANK); }

    public static PatronusShield emit(ServerLevel level, ServerPlayer owner, Vec3 origin, int rank, boolean phoenix) {
        var shield = TYPE.create(level, EntitySpawnReason.TRIGGERED);
        if (shield == null) return null;
        shield.owner = owner;
        shield.setPos(origin);
        shield.entityData.set(RANGE, rangeForRank(rank));
        shield.entityData.set(PHOENIX, phoenix);
        return level.addFreshEntity(shield) ? shield : null;
    }

    public int range() { return entityData.get(RANGE); }
    public boolean phoenix() { return entityData.get(PHOENIX); }

    public float radius(float age) {
        float progress = Math.clamp(age / EXPANSION_TICKS, 0f, 1f);
        return 1.3f + (range() - 1.3f) * progress * (.81f + .19f * progress);
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        double visible = 48 + range();
        return distance < visible * visible;
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel world)) return;
        if (tickCount >= PULSE_TICKS || owner == null || owner.level() != world || !owner.isAlive() || owner.hasDisconnected()) {
            discard();
            return;
        }
        double outer = radius(tickCount) + CONTACT_MARGIN;
        double inner = tickCount <= 1 ? 0 : Math.max(0, radius(tickCount - 1) - CONTACT_MARGIN);
        Vec3 origin = position();
        for (Dementor target : world.getEntitiesOfClass(Dementor.class, getBoundingBox().inflate(outer, 0, outer).expandTowards(0, outer, 0),
                e -> e.isAlive() && !e.isBanished() && !owner.isAlliedTo(e))) {
            var bounds = target.getBoundingBox();
            if (bounds.maxY < origin.y) continue;
            Vec3 center = bounds.getCenter();
            center = new Vec3(center.x, Math.max(center.y, origin.y), center.z);
            Vec3 offset = center.subtract(origin);
            double distance = offset.length();
            double previous = offset.add(target.oldPosition().subtract(target.position())).length();
            if (Math.min(previous, distance) > outer || Math.max(previous, distance) < inner
                    || world.clip(new ClipContext(origin, center, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, owner))
                    .getType() != HitResult.Type.MISS) continue;
            target.banish(origin);
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(RANGE, 25).define(PHOENIX, false); }
    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
    @Override protected void readAdditionalSaveData(ValueInput input) {}
    @Override protected void addAdditionalSaveData(ValueOutput output) {}
}
