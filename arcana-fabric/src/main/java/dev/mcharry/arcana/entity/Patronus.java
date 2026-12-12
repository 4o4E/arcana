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
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LinearInterpolationHandler;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class Patronus extends Entity {
    public static final EntityType<Patronus> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("patronus"),
            EntityType.Builder.of(Patronus::new, MobCategory.MISC).sized(1.5f, 2.2f).noSave().noSummon()
                    .clientTrackingRange(10).updateInterval(2)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("patronus"))));
    private static final EntityDataAccessor<Integer> FORM = SynchedEntityData.defineId(Patronus.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> CHANNELING = SynchedEntityData.defineId(Patronus.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> REMAINING = SynchedEntityData.defineId(Patronus.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> RANK = SynchedEntityData.defineId(Patronus.class, EntityDataSerializers.INT);
    private long deadline;

    public Patronus(EntityType<? extends Patronus> type, Level level) {
        super(type, level);
        setNoGravity(true);
        noPhysics = true;
    }

    public static void init() {}

    public void bind(PatronusForm form, long deadline, int rank) {
        this.deadline = deadline;
        entityData.set(FORM, form.ordinal());
        entityData.set(RANK, Math.clamp(rank, 3, 20));
    }

    public PatronusForm form() { return PatronusForm.byNetworkId(entityData.get(FORM)); }
    public boolean channeling() { return entityData.get(CHANNELING); }
    public void channeling(boolean value) { entityData.set(CHANNELING, value); }
    public int remaining() { return entityData.get(REMAINING); }
    public float modelScale() { return form().scale() * (1 + (entityData.get(RANK) - 3) * .042f); }

    @Override
    protected InterpolationHandler createInterpolationHandler() { return LinearInterpolationHandler.create(this, 2); }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel world)) return;
        long remaining = deadline - world.getGameTime();
        if (remaining <= 0) discard();
        else if (remaining <= 20) entityData.set(REMAINING, (int) remaining);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(FORM, 0).define(CHANNELING, false).define(REMAINING, 20).define(RANK, 3);
    }

    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
    @Override protected void readAdditionalSaveData(ValueInput input) {}
    @Override protected void addAdditionalSaveData(ValueOutput output) {}
}
