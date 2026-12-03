package dev.mcharry.arcana.effect;

import com.mojang.math.Transformation;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.effect.mixin.BlockDisplayAccess;
import dev.mcharry.arcana.effect.mixin.ChunkMapAccess;
import dev.mcharry.arcana.effect.mixin.FireworkAccess;
import dev.mcharry.arcana.effect.mixin.InteractionAccess;
import dev.mcharry.arcana.visual.mixin.DisplayAccess;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** Transforms render through ephemeral proxy bodies; effects always retain the real entity and its inventory. */
final class SpellBodies {
    private final ServerLevel level;
    private final Map<LivingEntity, Shape> shapes = new IdentityHashMap<>();
    private final Map<LivingEntity, Stone> stones = new IdentityHashMap<>();
    private final Map<LivingEntity, Compulsion> controls = new IdentityHashMap<>();
    private final Map<Entity, LivingEntity> aliases = new IdentityHashMap<>();
    private final Set<Entity> proxies = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Mob> restoreAi = Collections.newSetFromMap(new IdentityHashMap<>());

    SpellBodies(ServerLevel level) { this.level = level; }

    boolean isProxy(Entity entity) { return proxies.contains(entity); }
    boolean ownsAiOverride(Mob mob) { return restoreAi.contains(mob); }
    boolean petrified(LivingEntity entity) { var stone = stones.get(entity); return stone != null && stone.until > level.getGameTime(); }
    boolean compelled(LivingEntity entity) { var control = controls.get(entity); return control != null && control.until > level.getGameTime(); }
    boolean restrained(LivingEntity entity) { return petrified(entity) || compelled(entity); }
    LivingEntity alias(Entity proxy) { return aliases.get(proxy); }

    LivingEntity resolve(Entity hit) {
        var target = aliases.get(hit);
        if (target != null) return target;
        if (hit instanceof LivingEntity living && !isProxy(hit) && !stones.containsKey(living) && !shapes.containsKey(living)) return living;
        return null;
    }

    boolean hideFrom(Entity entity, ServerPlayer player) {
        if (entity == player) return false;
        if (shapes.containsKey(entity) || stones.containsKey(entity)) return true;
        var target = aliases.get(entity);
        return target == player && shapes.containsKey(player);
    }

    boolean stone(LivingEntity target, int ticks) {
        if (ticks <= 0) return false;
        long until = level.getGameTime() + ticks;
        var old = stones.get(target);
        if (old != null && !old.display.isRemoved() && !old.hitbox.isRemoved()) {
            old.until = Math.max(old.until, until);
            return true;
        }
        clear(target);
        float size = Math.clamp(Math.max(target.getBbHeight() * .9f, target.getBbWidth()), .8f, 1.7f);
        Vec3 anchor = target.position();
        var display = EntityTypes.BLOCK_DISPLAY.create(level, EntitySpawnReason.TRIGGERED);
        var hitbox = EntityTypes.INTERACTION.create(level, EntitySpawnReason.TRIGGERED);
        if (display == null || hitbox == null) return false;
        display.setPos(anchor);
        var dimensions = (DisplayAccess) display;
        dimensions.arcana$width(size + .1f);
        dimensions.arcana$height(size + .1f);
        dimensions.arcana$transform(new Transformation(new Vector3f(-size / 2, 0, -size / 2), null, new Vector3f(size), null));
        ((BlockDisplayAccess) display).arcana$blockState(Blocks.COBBLESTONE.defaultBlockState());
        hitbox.setPos(anchor);
        var interaction = (InteractionAccess) hitbox;
        interaction.arcana$width(size);
        interaction.arcana$height(size);
        if (!registerProxy(display, null) || !registerProxy(hitbox, target)) {
            removeProxy(display);
            removeProxy(hitbox);
            return false;
        }
        stones.put(target, new Stone(display, hitbox, anchor, size, until));
        immobilize(target);
        refreshTracking(target);
        return true;
    }

    boolean compel(LivingEntity caster, LivingEntity target, int rank, int ticks) {
        if (ticks <= 0 || petrified(target)) return false;
        controls.put(target, new Compulsion(caster, .43 + (rank - 1) * .012, level.getGameTime() + ticks));
        immobilize(target);
        SpellEffects.tell(target, "魂魄出窍 · 正在被操控");
        return true;
    }

    private void immobilize(LivingEntity target) {
        target.stopRiding();
        target.fallDistance = 0;
        SpellEffects.velocity(target, Vec3.ZERO);
        if (target instanceof Mob mob) {
            mob.setTarget(null);
            mob.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
            if (!mob.isNoAi()) { restoreAi.add(mob); mob.setNoAi(true); }
        }
        if (target instanceof ServerPlayer player) {
            Combat.cancelChant(player);
            if (player.isUsingItem()) player.stopUsingItem();
        }
    }

    void disguise(LivingEntity target, EntityType<? extends Mob> type, int ticks) {
        if (ticks <= 0 || petrified(target)) return;
        clearShape(target);
        var proxy = type.create(level, EntitySpawnReason.TRIGGERED);
        if (proxy == null) return;
        setupMob(proxy, target.position());
        align(proxy, target);
        shapes.put(target, new Shape(proxy, level.getGameTime() + ticks));
        if (!registerProxy(proxy, target)) shapes.remove(target);
        else refreshTracking(target);
    }

    Mob guardian(Vec3 position, double scale) {
        var wolf = EntityTypes.WOLF.create(level, EntitySpawnReason.TRIGGERED);
        if (wolf == null) return null;
        setupMob(wolf, position);
        wolf.setGlowingTag(true);
        wolf.setCustomName(Component.literal("守护神"));
        wolf.getAttribute(Attributes.SCALE).setBaseValue(scale);
        return registerProxy(wolf, null) ? wolf : null;
    }

    private static void setupMob(Mob mob, Vec3 position) {
        mob.setPos(position);
        mob.setNoAi(true);
        mob.setNoGravity(true);
        mob.setSilent(true);
        mob.setPermanentlyInvulnerable(true);
        mob.noPhysics = true;
    }

    void signal(Vec3 point, int color) {
        var firework = new ItemStack(Items.FIREWORK_ROCKET);
        firework.set(DataComponents.FIREWORKS, new Fireworks(0, List.of(new FireworkExplosion(
                FireworkExplosion.Shape.LARGE_BALL, IntList.of(color, 0xff3730), IntList.of(0x880b19), true, true))));
        var rocket = new FireworkRocketEntity(level, firework, point.x, point.y, point.z, true);
        rocket.setDeltaMovement(Vec3.ZERO);
        ((FireworkAccess) rocket).arcana$lifetime(1);
        registerProxy(rocket, null);
    }

    private boolean registerProxy(Entity proxy, LivingEntity target) {
        proxies.add(proxy);
        if (target != null) aliases.put(proxy, target);
        if (level.addFreshEntity(proxy)) return true;
        removeProxy(proxy);
        return false;
    }

    void removeProxy(Entity entity) {
        // Keep ownership visible to save/tracking hooks until the entity actually leaves the world.
        entity.discard();
        aliases.remove(entity);
        proxies.remove(entity);
    }

    void shatter(LivingEntity target) {
        Stone stone = stones.get(target);
        if (stone == null) return;
        Vec3 point = stone.anchor.add(0, stone.size / 2, 0);
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.COBBLESTONE.defaultBlockState()),
                point.x, point.y, point.z, 65, stone.size / 2, stone.size / 2, stone.size / 2, .07);
        level.playSound(null, point.x, point.y, point.z, SoundEvents.STONE_BREAK, SoundSource.BLOCKS, 1, .65f);
        clear(target);
    }

    void tick(long now) {
        for (var entry : List.copyOf(shapes.entrySet())) {
            var target = entry.getKey(); var shape = entry.getValue();
            if (!validHere(target) || now >= shape.until || shape.mob.isRemoved()) clearShape(target);
            else if (now % 2 == 0) align(shape.mob, target);
        }
        for (var entry : List.copyOf(stones.entrySet())) {
            var target = entry.getKey(); var stone = entry.getValue();
            if (!validHere(target) || now >= stone.until || stone.display.isRemoved() || stone.hitbox.isRemoved()) { clearStone(target); continue; }
            if (target.distanceToSqr(stone.anchor) > 1e-6) move(target, stone.anchor, target.getYRot(), target.getXRot());
            if (target.getDeltaMovement().lengthSqr() > 1e-6) SpellEffects.velocity(target, Vec3.ZERO);
            target.fallDistance = 0;
        }
        for (var entry : List.copyOf(controls.entrySet())) {
            var target = entry.getKey(); var control = entry.getValue();
            if (!validHere(control.caster) || !SpellEffects.canAffect(control.caster, target) || now >= control.until) { clearControl(target); continue; }
            if (now % 2 != 0) continue;
            Vec3 offset = control.caster.position().subtract(target.position()).multiply(1, 0, 1);
            double distance = offset.length();
            if (distance <= 1.2) continue;
            Vec3 step = offset.scale(Math.min(control.step, distance - 1.2) / distance);
            Vec3 next = target.position().add(step);
            if (!SpellTerrain.loaded(level, next) || !level.getWorldBorder().isWithinBounds(net.minecraft.core.BlockPos.containing(next))
                    || !level.noCollision(target, target.getBoundingBox().move(step))) continue;
            SpellEffects.velocity(target, Vec3.ZERO);
            move(target, next, (float) Math.toDegrees(Math.atan2(-step.x, step.z)), target.getXRot());
        }
        proxies.removeIf(entity -> {
            if (!entity.isRemoved()) return false;
            aliases.remove(entity);
            return true;
        });
    }

    private static void move(LivingEntity target, Vec3 to, float yaw, float pitch) {
        if (target instanceof ServerPlayer player) player.connection.teleport(to.x, to.y, to.z, yaw, pitch);
        else {
            target.setPos(to);
            target.setYRot(yaw);
            target.setYBodyRot(yaw);
            target.setYHeadRot(yaw);
            target.setXRot(pitch);
        }
    }

    private static void align(Mob mob, LivingEntity subject) {
        mob.setPos(subject.position());
        mob.setYRot(subject.getYRot());
        mob.setYHeadRot(subject.getYHeadRot());
        mob.setYBodyRot(subject.getYRot());
        mob.setXRot(subject.getXRot());
    }

    private boolean validHere(LivingEntity entity) { return SpellEffects.valid(entity) && entity.level() == level; }

    void clear(LivingEntity target) { clearShape(target); clearStone(target); clearControl(target); }

    private void clearShape(LivingEntity target) {
        Shape shape = shapes.remove(target);
        if (shape != null) { removeProxy(shape.mob); refreshTracking(target); }
    }

    private void clearStone(LivingEntity target) {
        Stone stone = stones.remove(target);
        if (stone != null) {
            removeProxy(stone.display);
            removeProxy(stone.hitbox);
            restoreAi(target);
            refreshTracking(target);
        }
    }

    private void clearControl(LivingEntity target) { if (controls.remove(target) != null) restoreAi(target); }
    private void restoreAi(LivingEntity target) { if (target instanceof Mob mob && restoreAi.remove(mob)) mob.setNoAi(false); }

    private void refreshTracking(Entity entity) {
        if (entity.isRemoved()) return;
        var tracker = ((ChunkMapAccess) level.getChunkSource().chunkMap).arcana$trackedEntities().get(entity.getId());
        if (tracker instanceof TrackingRefresh tracked) for (var player : level.players()) tracked.arcana$refresh(player);
    }

    void shutdown() {
        for (var target : List.copyOf(stones.keySet())) clearStone(target);
        for (var target : List.copyOf(shapes.keySet())) clearShape(target);
        for (var target : List.copyOf(controls.keySet())) clearControl(target);
        for (var proxy : List.copyOf(proxies)) removeProxy(proxy);
    }

    private record Shape(Mob mob, long until) {}
    private static final class Stone {
        final Display.BlockDisplay display; final Interaction hitbox; final Vec3 anchor; final float size;
        long until;
        Stone(Display.BlockDisplay display, Interaction hitbox, Vec3 anchor, float size, long until) {
            this.display = display; this.hitbox = hitbox; this.anchor = anchor; this.size = size; this.until = until;
        }
    }
    private record Compulsion(LivingEntity caster, double step, long until) {}
}
