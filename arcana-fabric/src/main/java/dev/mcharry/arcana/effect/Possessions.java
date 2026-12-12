package dev.mcharry.arcana.effect;

import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.nature.PossessionRules;
import dev.mcharry.arcana.net.PossessionNet;
import dev.mcharry.arcana.net.PossessionNet.Control;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class Possessions {
    private static final double MANA_PER_TICK = .25;
    private static final int STALE_INPUT_TICKS = 6;
    private final ServerLevel level;
    private final SpellBodies bodies;
    private final Map<ServerPlayer, Session> casters = new IdentityHashMap<>();
    private final Map<LivingEntity, Session> targets = new IdentityHashMap<>();
    private LivingEntity moving;
    private ServerPlayer acting;
    private long nextId;

    Possessions(ServerLevel level, SpellBodies bodies) {
        this.level = level;
        this.bodies = bodies;
        nextId = level.getRandom().nextLong();
    }

    Session control(ServerPlayer caster) { return casters.get(caster); }

    boolean target(LivingEntity entity) { return targets.containsKey(entity); }
    boolean involved(LivingEntity entity) { return targets.containsKey(entity) || casters.containsKey(entity); }
    boolean moves(LivingEntity entity) { return moving == entity; }
    boolean acts(LivingEntity entity) { return acting == entity; }

    private static boolean riding(LivingEntity entity) { return entity.isPassenger() || entity.isVehicle(); }

    // A null target during preflight means a shot into open space, not a free cancellation.
    String conflict(ServerPlayer caster, LivingEntity target) {
        if (riding(caster) || target != null && riding(target)) return "riding";
        if (involved(caster) || target != null && involved(target)) return "busy";
        if (bodies.petrified(caster) || target != null && bodies.petrified(target)) return "stone";
        if (Combat.isClashing(caster) || target != null && Combat.isClashing(target)) return "duel";
        if (target == null) return null;
        if (SpellEffects.boss(target)) return "boss";
        if (!SpellEffects.canAffect(caster, target) || caster.level() != level
                || !(target instanceof ServerPlayer) && caster.isAlliedTo(target)) return "protected";
        if (!(target instanceof Mob || target instanceof ServerPlayer) || !PossessionRules.allowed(target)) return "reserved";
        return null;
    }

    private static void stopNavigation(Mob mob) {
        mob.stopInPlace();
        mob.setTarget(null);
        var brain = mob.getBrain();
        brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        brain.eraseMemory(MemoryModuleType.LOOK_TARGET);
        brain.eraseMemory(MemoryModuleType.PATH);
        brain.eraseMemory(MemoryModuleType.RAM_TARGET);
    }

    boolean begin(ServerPlayer caster, LivingEntity target) {
        String reason = target == null ? "miss" : conflict(caster, target);
        if (reason == null && Combat.mana(caster) <= 0) reason = "mana";
        if (reason != null) {
            tell(caster, reason);
            return false;
        }
        var session = new Session(++nextId, caster, target, level.getGameTime());
        casters.put(caster, session);
        targets.put(target, session);
        try {
            bodies.clearShape(target);
            bodies.immobilize(target);
            bodies.immobilize(caster);
            if (target instanceof Mob mob) {
                // NoAI suspends selectors without stopping their already-running goals.
                for (var goal : List.copyOf(mob.getGoalSelector().getAvailableGoals())) if (goal.isRunning()) goal.stop();
                stopNavigation(mob);
            }
            PossessionRules.enter(target);
            SoulAppearance.set(target, 1);
            if (target instanceof ServerPlayer player && player.connection != null) player.closeContainer();
            if (caster.connection != null) caster.closeContainer();
            PossessionNet.view(caster, session.id, target.getId(), false);
            tell(caster, "start", target.getDisplayName());
            if (target instanceof ServerPlayer player) tell(player, "taken");
            return true;
        } catch (RuntimeException failure) {
            end(session);
            throw failure;
        }
    }

    void input(ServerPlayer caster, Control packet) {
        var session = control(caster);
        if (session == null || session.id != packet.session() || !packet.valid()) return;
        if ((packet.buttons() & Control.EXIT) != 0) {
            end(session);
            return;
        }
        if (!session.ready) return;
        long now = level.getGameTime();
        // Allow a small catch-up burst after network jitter. A valid EXIT is never throttled.
        if (session.inputAt != now) session.inputs = 0;
        if (session.inputs >= 4) return;
        session.inputs++;
        session.actions |= packet.buttons() & (Control.ATTACK | Control.USE);
        session.buttons = packet.buttons();
        session.yaw = Mth.wrapDegrees(packet.yaw());
        session.pitch = Mth.clamp(packet.pitch(), -90, 90);
        session.inputAt = now;
    }

    void tick(long now) {
        for (Session session : List.copyOf(casters.values())) {
            if (control(session.caster) != session) continue;
            if (!SpellEffects.canAffect(session.caster, session.target) || session.caster.level() != level
                    || session.target.isRemoved() || session.caster.isRemoved()
                    || Combat.isClashing(session.caster) || Combat.isClashing(session.target)) {
                end(session);
                continue;
            }
            // Check both ends even when another mod bypasses startRiding. Never move or bill an invalid pair.
            if (riding(session.caster) || riding(session.target)) {
                end(session, "riding");
                continue;
            }
            if (session.target instanceof Mob mob) {
                if (!mob.isNoAi()) mob.setNoAi(true);
                if (!mob.getNavigation().isDone() || mob.getTarget() != null) stopNavigation(mob);
            }
            if (Combat.drainMana(session.caster, MANA_PER_TICK) < MANA_PER_TICK || Combat.mana(session.caster) == 0) {
                end(session, "mana");
                continue;
            }

            long age = now - session.started;
            if (age < SoulAppearance.RISE_TICKS) {
                SoulAppearance.set(session.target, (int) age + 1);
                continue;
            }
            if (!session.ready) {
                session.ready = true;
                PossessionRules.hint(session.caster, session.ability);
                SoulAppearance.set(session.target, SoulAppearance.CONTROLLED);
                PossessionNet.view(session.caster, session.id, session.target.getId(), true);
            }
            move(session, now);
            act(session);
            if ((session.buttons & Control.HOLD_USE) == 0 && session.target instanceof ServerPlayer player && player.isUsingItem()) {
                player.releaseUsingItem();
            }
        }
    }

    private void move(Session session, long now) {
        LivingEntity target = session.target;
        if (now - session.inputAt > STALE_INPUT_TICKS) {
            session.buttons = 0;
            session.actions = 0;
        }
        int buttons = session.buttons;
        double forward = axis(buttons, Control.FORWARD, Control.BACK);
        double side = axis(buttons, Control.RIGHT, Control.LEFT);
        boolean sneak = (buttons & Control.SNEAK) != 0;
        boolean sprint = (buttons & Control.SPRINT) != 0 && forward > 0 && !sneak;
        double speed = sneak ? .075 : sprint ? .27 : .20;
        double radians = Math.toRadians(session.yaw);
        double sin = Math.sin(radians), cos = Math.cos(radians);
        Vec3 planar = new Vec3(side * -cos - forward * sin, 0, forward * cos - side * sin);
        if (planar.lengthSqr() > 1) planar = planar.normalize();
        planar = planar.scale(speed);
        // Bursts use the normal collision, chunk and world-border checks below.
        if (now < session.burstUntil && now - session.inputAt <= STALE_INPUT_TICKS
                && (session.ability != PossessionRules.Action.SWIM || target.isInWater()))
            planar = new Vec3(-sin, 0, cos).scale(.48);
        Vec3 before = target.position();
        Vec3 next = before.add(planar);
        if (!SpellTerrain.loaded(level, next) || !level.getWorldBorder().isWithinBounds(BlockPos.containing(next))) planar = Vec3.ZERO;
        boolean jump = (buttons & Control.JUMP) != 0;
        if (session.lift > 0) {
            session.vertical = session.lift;
            session.lift = 0;
        } else if (target.isInWater()) session.vertical = jump ? .12 : -.035;
        else if (target.onGround() && jump) session.vertical = .42;
        else session.vertical = Math.max(-3.92, (session.vertical - .08) * .98);

        float oldYaw = target.getYRot(), oldPitch = target.getXRot();
        target.setYRot(session.yaw);
        target.setXRot(session.pitch);
        target.setYHeadRot(session.yaw);
        target.setYBodyRot(session.yaw);
        target.setShiftKeyDown(sneak);
        target.setSprinting(sprint);
        moving = target;
        try {
            target.move(MoverType.SELF, planar.add(0, session.vertical, 0));
        } finally {
            moving = null;
        }
        if (target.verticalCollision) session.vertical = 0;
        target.setDeltaMovement(Vec3.ZERO);
        if (target instanceof ServerPlayer player && player.connection != null && (!before.equals(target.position())
                || oldYaw != session.yaw || oldPitch != session.pitch)) {
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), session.yaw, session.pitch);
        }
    }

    private void act(Session session) {
        int actions = session.actions;
        session.actions = 0;
        if (actions == 0) return;
        long now = level.getGameTime();
        if (now < session.nextAttack) actions &= ~Control.ATTACK;
        if (now < session.nextUse) actions &= ~Control.USE;
        if (actions == 0) return;
        if ((actions & Control.ATTACK) != 0) session.nextAttack = now + 4;
        if ((actions & Control.USE) != 0) session.nextUse = now + 4;
        LivingEntity body = session.target;
        var player = body instanceof ServerPlayer target ? target : null;
        double reach = player == null ? Math.min(4, 2.5 + body.getBbWidth() * .5)
                : Math.max(player.entityInteractionRange(), player.blockInteractionRange());
        HitResult hit = ProjectileUtil.getHitResultOnViewVector(body,
                other -> !other.isSpectator() && other.isPickable(), reach);
        if ((actions & Control.ATTACK) != 0 && hit instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity other && SpellEffects.canAffect(session.caster, other)
                && SpellEffects.canAffect(body, other) && (player == null || player.isWithinEntityInteractionRange(other, 0))) {
            if (player == null) {
                // Passive mobs may have no attack damage attribute at all.
                if (body instanceof Mob mob && mob.getAttributes().hasAttribute(Attributes.ATTACK_DAMAGE)) {
                    mob.doHurtTarget(level, other);
                }
            } else {
                acting = player;
                try { player.attack(other); } finally { acting = null; }
            }
            body.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
        }
        if ((actions & Control.USE) == 0 || control(session.caster) != session || !body.isAlive()) return;
        if (player == null) {
            switch (session.ability) {
                case NONE -> { return; }
                case SNIFF, ALERT, TRACK -> PossessionRules.sense(session.caster, body, session.ability);
                case FLAP -> session.lift = .48;
                case LEAP -> { if (body.onGround()) session.lift = .64; }
                case DASH -> session.burstUntil = now + 6;
                case SWIM -> { if (body.isInWater()) session.burstUntil = now + 9; }
            }
            session.nextUse = now + 20;
            return;
        }
        acting = player;
        try { use(session.caster, player, hit); } finally { acting = null; }
    }

    private void use(ServerPlayer caster, ServerPlayer player, HitResult hit) {
        if (player.isUsingItem()) return;
        var hand = InteractionHand.MAIN_HAND;
        var item = player.getItemInHand(hand);
        InteractionResult result = InteractionResult.PASS;
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = block.getBlockPos();
            if (!level.mayInteract(caster, pos) || !level.mayInteract(player, pos)
                    || !player.isWithinBlockInteractionRange(pos, 0) || SpellTerrain.temporary(level, pos)) return;
            result = player.gameMode.useItemOn(player, level, item, hand, block);
        } else if (hit instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            if (!level.mayInteract(caster, entity.blockPosition()) || !level.mayInteract(player, entity.blockPosition())
                    || !player.isWithinEntityInteractionRange(entity, 0)) return;
            result = player.interactOn(entity, hand, entityHit.getLocation().subtract(entity.position()));
        }
        if (result == InteractionResult.PASS && !item.isEmpty()) result = player.gameMode.useItem(player, level, item, hand);
        if (result.consumesAction()) player.swing(hand, SwingAnimation.DEFAULT, true);
    }

    boolean chat(ServerPlayer sender, PlayerChatMessage packet) {
        if (targets.containsKey(sender)) return false;
        Session session = control(sender);
        if (session == null || !(session.target instanceof ServerPlayer speaker)) return true;
        if (!session.ready) return false;
        var text = packet.filterMask().applyWithFormatting(packet.signedContent());
        if (text != null) {
            Component line = Component.literal("<").append(speaker.getDisplayName()).append(" · 附身> ").append(text);
            level.getServer().getPlayerList().broadcastSystemMessage(line, false);
            com.mojang.logging.LogUtils.getLogger().info("[Imperio] {} spoke through {}", sender.getScoreboardName(), speaker.getScoreboardName());
        }
        return false;
    }

    void clear(LivingEntity entity) {
        var session = targets.get(entity);
        if (session == null) session = casters.get(entity);
        if (session != null) end(session);
    }

    void shutdown() {
        for (Session session : List.copyOf(casters.values())) end(session);
    }

    private void end(Session session) { end(session, "end"); }

    private void end(Session session, String reason) {
        if (!casters.remove(session.caster, session)) return;
        var target = session.target;
        try {
            // Keep the target locked until species cleanup has discarded queued attacks and grips.
            PossessionRules.leave(target);
            if (target instanceof Mob mob) stopNavigation(mob);
        } finally {
            targets.remove(target, session);
            SoulAppearance.set(target, 0);
            target.setShiftKeyDown(false);
            target.setSprinting(false);
            target.stopUsingItem();
            bodies.restoreAi(target);
            PossessionNet.view(session.caster, session.id, -1, false);
            tell(session.caster, reason);
            if (target instanceof ServerPlayer player) tell(player, "restored");
        }
    }

    static void tell(ServerPlayer player, String key, Object... args) {
        if (player.connection != null && !player.hasDisconnected()) {
            player.sendSystemMessage(Component.translatable("arcana.possession." + key, args));
        }
    }

    private static int axis(int buttons, int positive, int negative) {
        return ((buttons & positive) == 0 ? 0 : 1) - ((buttons & negative) == 0 ? 0 : 1);
    }

    static final class Session {
        final long id;
        final ServerPlayer caster;
        final LivingEntity target;
        final long started;
        long inputAt = Long.MIN_VALUE / 2;
        final PossessionRules.Action ability;
        long nextUse, nextAttack, burstUntil;
        double lift;
        boolean ready;
        int buttons, actions, inputs;
        float yaw, pitch;
        double vertical;

        Session(long id, ServerPlayer caster, LivingEntity target, long started) {
            this.id = id;
            this.caster = caster;
            this.target = target;
            this.ability = PossessionRules.action(target);
            this.started = started;
            yaw = target.getYRot();
            pitch = target.getXRot();
        }
    }
}
