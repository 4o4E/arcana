package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.item.ArcanaItems;
import java.util.Comparator;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class TrainingDummy extends PathfinderMob {
    private static final int SHOT_INTERVAL = 100;
    private static final int CHANT_TICKS = 20;
    private static final double MAX_MANA = 1000;
    private static final double MANA_REGEN = 100;

    public static final EntityType<TrainingDummy> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, Arcana.id("training_dummy"),
            EntityType.Builder.of(TrainingDummy::new, MobCategory.MISC).sized(.62f, 1.86f).eyeHeight(1.59f)
                    .clientTrackingRange(8).updateInterval(2).noLootTable()
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("training_dummy"))));
    public static final Item SPAWN_EGG = Registry.register(BuiltInRegistries.ITEM, Arcana.id("training_dummy_spawn_egg"),
            new SpawnEggItem(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, Arcana.id("training_dummy_spawn_egg")))
                    .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(TYPE, new CompoundTag()))));

    private Vec3 anchor;
    private float anchorYaw;
    private float anchorPitch;
    private boolean paused;
    private double mana = MAX_MANA;
    private int nextCast = SHOT_INTERVAL - CHANT_TICKS;

    public TrainingDummy(EntityType<? extends TrainingDummy> type, Level level) {
        super(type, level);
        setSilent(true);
        setNoAi(true);
        setNoGravity(true);
        setPermanentlyInvulnerable(true);
        setPersistenceRequired();
        setDropChance(EquipmentSlot.MAINHAND, 0);
    }

    public static void init() {
        FabricDefaultAttributeRegistry.register(TYPE, createMobAttributes());
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("arcana").then(Commands.literal("testnpc")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("spawn").executes(c -> spawn(c.getSource())))
                        .then(Commands.literal("status").executes(c -> control(c.getSource(), "status")))
                        .then(Commands.literal("pause").executes(c -> control(c.getSource(), "pause")))
                        .then(Commands.literal("resume").executes(c -> control(c.getSource(), "resume")))
                        .then(Commands.literal("remove").executes(c -> control(c.getSource(), "remove"))))));
    }

    public boolean isPaused() { return paused; }

    public boolean spendMana(double amount) {
        if (!Double.isFinite(amount) || amount < 0 || mana + 1e-8 < amount) return false;
        mana = Math.max(0, mana - amount);
        return true;
    }

    public void afterClash() {
        nextCast = tickCount + SHOT_INTERVAL - CHANT_TICKS;
    }

    @Override
    public boolean isPushable() { return false; }

    @Override
    public boolean isPushedByFluid() { return false; }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel)) return;
        if (dev.mcharry.arcana.effect.SpellEffects.compelled(this)) return;
        if (anchor == null) bind(position(), getYRot(), getXRot());
        if (!ArcanaItems.isWand(getMainHandItem())) setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        if (tickCount % 20 == 0) mana = Math.min(MAX_MANA, mana + MANA_REGEN);
        if (position().distanceToSqr(anchor) > .003) snapTo(anchor, anchorYaw, anchorPitch);
        setDeltaMovement(Vec3.ZERO);
        setYRot(anchorYaw);
        setXRot(anchorPitch);
        setYHeadRot(anchorYaw);
        setYBodyRot(anchorYaw);
        if (paused || tickCount < nextCast || Combat.isClashing(this)) return;
        nextCast = tickCount + SHOT_INTERVAL;
        Combat.castNpc(this, "avada_kedavra", 1);
    }

    private void bind(Vec3 position, float yaw, float pitch) {
        anchor = position;
        anchorYaw = yaw;
        anchorPitch = pitch;
        snapTo(position, yaw, pitch);
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (anchor != null) {
            output.putBoolean("ArcanaAnchored", true);
            output.putDouble("AnchorX", anchor.x);
            output.putDouble("AnchorY", anchor.y);
            output.putDouble("AnchorZ", anchor.z);
            output.putFloat("AnchorYaw", anchorYaw);
            output.putFloat("AnchorPitch", anchorPitch);
        }
        output.putDouble("ArcanaMana", mana);
        output.putBoolean("ArcanaPaused", paused);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        if (input.getBooleanOr("ArcanaAnchored", false)) {
            anchor = new Vec3(input.getDoubleOr("AnchorX", getX()), input.getDoubleOr("AnchorY", getY()), input.getDoubleOr("AnchorZ", getZ()));
            anchorYaw = input.getFloatOr("AnchorYaw", getYRot());
            anchorPitch = input.getFloatOr("AnchorPitch", getXRot());
        }
        paused = input.getBooleanOr("ArcanaPaused", false);
        mana = Math.clamp(input.getDoubleOr("ArcanaMana", MAX_MANA), 0, MAX_MANA);
    }

    private static int spawn(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        Vec3 pos = source.getPosition();
        if (!level.hasChunkAt(BlockPos.containing(pos))) {
            source.sendFailure(Component.literal("测试木桩需要生成在已加载的区域。"));
            return 0;
        }
        TrainingDummy dummy = TYPE.create(level, EntitySpawnReason.COMMAND);
        if (dummy == null) return 0;
        dummy.bind(pos, source.getRotation().y, source.getRotation().x);
        if (!level.noBlockCollision(dummy, dummy.getBoundingBox()) || !level.addFreshEntity(dummy)) {
            source.sendFailure(Component.literal("测试木桩需要放在无碰撞的两格高空位。"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("已生成测试木桩。"), true);
        return 1;
    }

    private static int control(CommandSourceStack source, String action) {
        Vec3 pos = source.getPosition();
        TrainingDummy dummy = source.getLevel().getEntitiesOfClass(TrainingDummy.class, new AABB(pos, pos).inflate(48))
                .stream().min(Comparator.comparingDouble(entity -> entity.distanceToSqr(pos))).orElse(null);
        if (dummy == null) {
            source.sendFailure(Component.literal("附近没有测试木桩。"));
            return 0;
        }
        switch (action) {
            case "pause" -> {
                dummy.paused = true;
                Combat.cancelChant(dummy);
                source.sendSuccess(() -> Component.literal("已暂停测试木桩。"), true);
            }
            case "resume" -> {
                dummy.paused = false;
                dummy.afterClash();
                source.sendSuccess(() -> Component.literal("已恢复测试木桩。"), true);
            }
            case "remove" -> {
                Combat.cancelChant(dummy);
                dummy.discard();
                source.sendSuccess(() -> Component.literal("已移除测试木桩。"), true);
            }
            default -> source.sendSuccess(() -> Component.literal("测试木桩：" + (dummy.paused ? "暂停" : "运行")
                    + "，魔力 " + (int) dummy.mana + "/" + (int) MAX_MANA), false);
        }
        return 1;
    }
}
