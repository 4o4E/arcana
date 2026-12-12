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
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/** Short-lived visual only. The ward applies the pulse on the server when this wave is emitted. */
public final class PatronusWave extends Entity {
    public static final int OPENING_TICKS = 25;
    public static final int CHANNEL_TICKS = 20;
    public static final EntityType<PatronusWave> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("patronus_wave"),
            EntityType.Builder.of(PatronusWave::new, MobCategory.MISC).sized(.12f, .12f).noSave().noSummon()
                    .clientTrackingRange(10).updateInterval(1)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("patronus_wave"))));
    private static final EntityDataAccessor<Integer> RADIUS = SynchedEntityData.defineId(PatronusWave.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> FAN = SynchedEntityData.defineId(PatronusWave.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> OPENING = SynchedEntityData.defineId(PatronusWave.class, EntityDataSerializers.BOOLEAN);

    private PatronusWave(EntityType<? extends PatronusWave> type, Level level) {
        super(type, level);
        setNoGravity(true);
        noPhysics = true;
    }

    public static void init() {}

    public static void emit(ServerLevel level, Vec3 origin, float yaw, int radius, boolean fan, boolean opening) {
        PatronusWave wave = TYPE.create(level, EntitySpawnReason.TRIGGERED);
        if (wave == null) return;
        wave.snapTo(origin, yaw, 0);
        wave.entityData.set(RADIUS, radius);
        wave.entityData.set(FAN, fan);
        wave.entityData.set(OPENING, opening);
        level.addFreshEntity(wave);
    }

    public int radius() { return entityData.get(RADIUS); }
    public boolean fan() { return entityData.get(FAN); }
    public boolean opening() { return entityData.get(OPENING); }
    public int duration() { return opening() ? OPENING_TICKS : CHANNEL_TICKS; }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        double visibleDistance = 48 + radius();
        return distance < visibleDistance * visibleDistance;
    }

    @Override
    public void tick() {
        super.tick();
        if (level() instanceof ServerLevel && tickCount >= duration()) discard();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(RADIUS, 4).define(FAN, true).define(OPENING, true);
    }

    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
    @Override protected void readAdditionalSaveData(ValueInput input) {}
    @Override protected void addAdditionalSaveData(ValueOutput output) {}
}
