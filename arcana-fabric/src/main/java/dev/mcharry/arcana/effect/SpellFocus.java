package dev.mcharry.arcana.effect;

import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.visual.SpellVisuals;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class SpellFocus {
    private static final int WINDOW = 40;
    private static final String CRUCIO = "crucio";
    private static final String LIFT = "wingardium_leviosa";
    private final Map<ServerPlayer, Link> links = new IdentityHashMap<>();
    private final ServerLevel level;

    SpellFocus(ServerLevel level) { this.level = level; }

    static double liftRange(int rank) { return Math.clamp(9 + (Math.clamp(rank, 1, SpellCatalog.MAX_RANK) - 1) * .65, 3, 28); }

    void launch(ServerPlayer player, int rank, double range, double speed) {
        clearCaster(player);
        Link link = crucioLink(player, rank, range, speed);
        links.put(player, link);
        showHint(link);
    }

    private Link crucioLink(ServerPlayer player, int rank, double range, double speed) {
        long travel = (long) Math.ceil(range / speed) + 3;
        var spell = SpellCatalog.get(CRUCIO);
        return new Link(player, CRUCIO, rank, Math.clamp(Math.min(range, 17 + (rank - 1) * .4), 3, 28),
                level.getGameTime() + travel, Math.clamp(spell.duration(rank), 20, 100));
    }

    void hit(ServerPlayer player, LivingEntity target, int rank) {
        Link link = links.get(player);
        if (link == null || link.lift() || link.rank != rank || link.target != null) {
            var spell = SpellCatalog.get(CRUCIO);
            clearCaster(player);
            link = crucioLink(player, rank, spell.range(), spell.speed());
            links.put(player, link);
        }
        link.target = target;
        link.readyUntil = level.getGameTime() + WINDOW;
        showHint(link);
    }

    void prepareLift(ServerPlayer player, LivingEntity living, int rank, int duration, Vec3 impact) {
        double range = liftRange(rank);
        Vec3 eye = player.getEyePosition(), look = player.getLookAngle().normalize();
        double available = SpellTerrain.loadedDepth(level, eye, look, Math.min(range, eye.distanceTo(impact)));
        Vec3 end = eye.add(look.scale(available));
        Entity target = null;
        double best = Double.POSITIVE_INFINITY;
        for (var item : level.getEntitiesOfClass(ItemEntity.class, new AABB(eye, end).inflate(.25), entry -> SpellEffects.itemAllowed(player, entry))) {
            var hit = item.getBoundingBox().inflate(.17).clip(eye, end);
            if (hit.isEmpty()) continue;
            double distance = hit.get().distanceToSqr(eye);
            if (distance < best) { target = item; best = distance; }
        }
        if (target == null && living != null && (living instanceof ServerPlayer || living instanceof Mob)
                && !(living instanceof TrainingDummy) && !SpellEffects.boss(living) && SpellEffects.canAffect(player, living)) target = living;
        if (target == null) { ArcanaNet.hudHint(player, "请瞄准掉落物或可漂浮的生物", false); return; }
        clearCaster(player);
        Link link = new Link(player, LIFT, rank, range, level.getGameTime() + WINDOW, Math.clamp(duration, 20, 200));
        link.target = target;
        link.depth = Math.clamp(target.getBoundingBox().getCenter().distanceTo(eye), 2, range - .5);
        links.put(player, link);
        showHint(link);
    }

    void action(ServerPlayer player, int action) {
        Link link = links.get(player);
        if (link == null) return;
        long now = level.getGameTime();
        if (action == 1) {
            if (link.held) {
                pause(link);
                if (now >= link.readyUntil) clearCaster(player);
                else showHint(link);
            }
            return;
        }
        if (!validCaster(link) || !link.held && now >= link.readyUntil || link.target != null && !validTarget(link)) return;
        if (action == 0 && !link.held) {
            link.held = true;
            link.nextPulse = now;
            link.nextDamage = now;
            showHint(link);
        } else if (link.held && link.lift() && (action == 2 || action == 3)) {
            link.depth = Math.clamp(link.depth + (action == 2 ? 1.1 : -1.1), 2, link.range - .5);
        }
    }

    void releaseTarget(Entity target) {
        for (Link link : List.copyOf(links.values())) if (link.target == target) clearCaster(link.player);
    }

    void clearCaster(LivingEntity caster) {
        if (caster instanceof ServerPlayer player) {
            Link link = links.remove(player);
            if (link != null) {
                pause(link);
                ArcanaNet.hudHint(player, "", true);
            }
        }
    }

    private static void showHint(Link link) {
        String hint;
        if (link.lift()) hint = link.held ? "正在操控 · 滚轮调整远近" : "已锁定目标 · 按住右键操控";
        else if (link.target == null) hint = "钻心剜骨 · 可提前按住右键续伤";
        else hint = link.held ? "钻心剜骨 · 正在引导" : "钻心剜骨命中 · 按住右键续伤";
        if (!hint.equals(link.hint)) {
            link.hint = hint;
            ArcanaNet.hudHint(link.player, hint, true);
        }
    }

    private void pause(Link link) {
        if (!link.held) return;
        link.held = false;
        SpellVisuals.endFocus(level, link);
        if (link.lift() && link.target != null && !link.target.isRemoved()) {
            SpellEffects.velocity(link.target, new Vec3(0, Math.min(link.target.getDeltaMovement().y, 0), 0));
        }
    }

    void shutdown() { for (ServerPlayer player : List.copyOf(links.keySet())) clearCaster(player); }

    private boolean validCaster(Link link) {
        return SpellEffects.valid(link.player) && link.player.level() == level && ArcanaItems.isWand(link.player.getMainHandItem())
                && !Combat.isClashing(link.player) && !SpellEffects.silenced(link.player, link.id);
    }

    private boolean validTarget(Link link) {
        Entity target = link.target;
        return target.isAlive() && target.level() == level && link.player.hasLineOfSight(target)
                && link.player.getEyePosition().distanceToSqr(target.getBoundingBox().getCenter()) <= link.range * link.range
                && (target instanceof LivingEntity living ? SpellEffects.canAffect(link.player, living) && (!link.lift() || !SpellEffects.restrained(living))
                : target instanceof ItemEntity item && SpellEffects.itemAllowed(link.player, item));
    }

    void tick(long now) {
        for (Link link : List.copyOf(links.values())) {
            if (!validCaster(link) || link.target != null && !validTarget(link)
                    || (!link.held || link.target == null) && now >= link.readyUntil || link.remaining <= 0) {
                clearCaster(link.player);
                continue;
            }
            if (!link.held || link.target == null) continue;
            if (now >= link.nextPulse) {
                var owner = ArcanaItems.wandOwner(link.player.getMainHandItem());
                double cost = owner == null || owner.equals(link.player.getUUID()) ? 1 : 1.3;
                if (Combat.mana(link.player) + 1e-8 < cost) {
                    clearCaster(link.player);
                    ArcanaNet.hudHint(link.player, "蓝量不足，引导已结束", false);
                    continue;
                }
                Combat.drainMana(link.player, cost);
                link.nextPulse = now + 2;
            }
            var aimAt = link.target.getBoundingBox().getCenter();
            if (now >= link.nextSound) {
                SpellVisuals.focusSound(link.player, aimAt, link.lift());
                link.nextSound = now + (link.lift() ? 12 : 9);
            }
            if (link.lift()) lift(link);
            else if (now >= link.nextDamage && link.target instanceof LivingEntity target) {
                link.nextDamage = now + 10;
                SpellEffects.damage(level, link.player, target, SpellCatalog.get(CRUCIO).damage(link.rank) * .35);
            }
            if (now % 4 == 0) SpellVisuals.focus(level, link, link.player, link.id, aimAt);
            link.remaining--;
        }
    }

    private void lift(Link link) {
        Vec3 eye = link.player.getEyePosition();
        Vec3 direction = link.player.getLookAngle().normalize();
        double depth = SpellTerrain.loadedDepth(level, eye, direction, link.depth);
        if (depth < .1) return;
        var hit = level.clip(new ClipContext(eye, eye.add(direction.scale(depth)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, link.player));
        if (hit.getType() != HitResult.Type.MISS) depth = Math.max(.55, eye.distanceTo(hit.getLocation()) - .65);
        var movement = eye.add(direction.scale(depth)).subtract(link.target.getBoundingBox().getCenter()).scale(.36);
        if (movement.lengthSqr() > .69) movement = movement.normalize().scale(.83);
        if (link.target instanceof Mob mob && mob.isNoAi()) {
            Vec3 next = mob.position().add(movement);
            if (SpellTerrain.loaded(level, next) && level.noCollision(mob, mob.getBoundingBox().move(movement))) mob.setPos(next);
        } else SpellEffects.velocity(link.target, movement.add(0, .075, 0));
    }

    private static final class Link {
        final ServerPlayer player;
        final String id;
        final int rank;
        final double range;
        Entity target;
        long readyUntil, nextPulse, nextDamage, nextSound;
        int remaining;
        boolean held;
        String hint = "";
        double depth;
        Link(ServerPlayer player, String id, int rank, double range, long readyUntil, int remaining) {
            this.player = player; this.id = id; this.rank = rank; this.range = range;
            this.readyUntil = readyUntil; this.remaining = remaining;
        }
        boolean lift() { return id.equals(LIFT); }
    }
}
