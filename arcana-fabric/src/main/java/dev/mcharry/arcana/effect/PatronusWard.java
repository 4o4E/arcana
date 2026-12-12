package dev.mcharry.arcana.effect;

import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.entity.Dementor;
import dev.mcharry.arcana.entity.Patronus;
import dev.mcharry.arcana.entity.PatronusForm;
import dev.mcharry.arcana.entity.PatronusShield;
import dev.mcharry.arcana.entity.PatronusWave;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.visual.SpellVisuals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

final class PatronusWard {
    private static final int HOLD_TICKS = 10;
    private static final int HEARTBEAT_TIMEOUT = 18;
    private static final int SILVER = 0xecfaff;
    private static final int ICE_BLUE = 0x9bd9ff;

    private enum Stage {
        SPARK(5, 4, 30, 36), MIST(10, 6, 25, 52), BODY(30, 12, 20, 70),
        GUARD(60, 20, 16, 84), MASTER(120, 32, 14, 100);

        final int duration, radius, interval, fear;
        Stage(int seconds, int radius, int interval, int fear) {
            this.duration = seconds * 20;
            this.radius = radius;
            this.interval = interval;
            this.fear = fear;
        }
    }

    private final ServerLevel level;
    private final LivingEntity caster;
    private final Stage stage;
    private final long start;
    private final long end;
    private final int rank;
    private final PatronusForm form;
    private Patronus spirit;
    private PatronusShield shield;
    private Boolean shieldRoll;
    private ItemStack channelWand;
    private long heldSince, lastHeartbeat, nextPulse, nextGift, nextShield;
    private boolean channeling;
    private Dementor threat;

    PatronusWard(ServerLevel level, LivingEntity caster, int rank) {
        this.level = level;
        this.caster = caster;
        this.rank = rank;
        stage = Stage.values()[Math.min(rank, 5) - 1];
        start = level.getGameTime();
        end = start + stage.duration;
        Vec3 origin = caster.position();
        form = stage.ordinal() >= Stage.BODY.ordinal() ? Combat.patronus(caster) : null;
        if (form != null) {
            spirit = Patronus.TYPE.create(level, EntitySpawnReason.TRIGGERED);
            if (spirit != null) {
                spirit.bind(form, end, rank);
                spirit.snapTo(origin.add(0, .15, 0), caster.getYRot(), 0);
                if (!level.addFreshEntity(spirit)) spirit = null;
            }
        }
        if (stage != Stage.SPARK) SpellEffects.potion(caster, MobEffects.ABSORPTION, stage.duration, rank >= 5 ? 1 : 0);
        pulse(origin, true);
        if (caster instanceof ServerPlayer player) {
            var title = Component.translatable("arcana.patronus.stage." + (stage.ordinal() + 1));
            if (form != null) title.append(" · ").append(form.title());
            player.sendOverlayMessage(Component.translatable("arcana.patronus.released", title));
        }
    }

    void input(ServerPlayer player, int action) {
        long now = level.getGameTime();
        if (action == 1) stopChannel();
        else if (action == 0 && channelWand == null) {
            channelWand = player.getMainHandItem();
            heldSince = now;
            lastHeartbeat = now;
        } else if (action == ArcanaNet.Focus.HEARTBEAT && channelWand == player.getMainHandItem()) lastHeartbeat = now;
    }

    boolean tick() {
        long now = level.getGameTime();
        if (now >= end || !SpellEffects.valid(caster) || caster.level() != level || spirit != null && spirit.isRemoved()) return false;
        if (channelWand != null && caster instanceof ServerPlayer player) {
            if (now - lastHeartbeat > HEARTBEAT_TIMEOUT || channelWand != player.getMainHandItem()
                    || !Combat.canChannelPatronus(player)) stopChannel();
            else if (!channeling && now - heldSince >= HOLD_TICKS) {
                channeling = true;
                if (spirit != null) spirit.channeling(true);
                if (shieldRoll == null) shieldRoll = spirit != null && PatronusShield.roll(rank, caster.getRandom());
                player.sendOverlayMessage(Boolean.TRUE.equals(shieldRoll)
                        ? Component.translatable("arcana.patronus.shield", PatronusShield.rangeForRank(rank))
                        : Component.translatable("arcana.patronus.channeling"));
            }
        }
        long age = now - start;
        if (channeling) {
            if (Boolean.TRUE.equals(shieldRoll) && caster instanceof ServerPlayer player) {
                if (now >= nextShield) expandShield(player, now);
            } else if (now >= nextPulse) {
                nextPulse = now + stage.interval;
                pulse(caster.position(), false);
            }
        }
        if (spirit != null) moveSpirit(age);
        else if (now % (channeling ? 2 : 5) == 0) {
            Vec3 point = SpellVisuals.muzzle(caster).add(caster.getLookAngle().scale(.25));
            SpellEffects.dust(level, point, SILVER, stage == Stage.MIST ? 1.25f : .7f, 5, stage == Stage.MIST ? .4 : .12);
            if (stage == Stage.MIST && now % 4 == 0) arc(caster.position(), SpellEffects.horizontal(caster), 1.7, false, 10);
        }
        return true;
    }

    private void stopChannel() {
        channelWand = null;
        channeling = false;
        threat = null;
        if (spirit != null) spirit.channeling(false);
        if (shield != null) {
            shield.discard();
            shield = null;
        }
    }

    private void expandShield(ServerPlayer player, long now) {
        if (Combat.mana(player) < PatronusShield.MANA_COST) {
            stopChannel();
            player.sendOverlayMessage(Component.translatable("arcana.patronus.shield_empty"));
            return;
        }
        nextShield = now + PatronusShield.PULSE_TICKS;
        Vec3 center = caster.position().add(0, .04, 0);
        Vec3 front = center.add(SpellEffects.horizontal(caster).scale(1.9));
        if (SpellEffects.clearRay(level, caster, center, front)
                && SpellEffects.clearRay(level, caster, center.add(0, .73, 0), front.add(0, .73, 0))) center = front;
        if (shield != null && !shield.isRemoved()) shield.discard();
        shield = PatronusShield.emit(level, player, center, rank, form == PatronusForm.PHOENIX);
        if (shield != null) {
            Combat.trySpendMana(player, PatronusShield.MANA_COST);
            level.playSound(null, center.x, center.y, center.z, SoundEvents.AMETHYST_BLOCK_CHIME, caster.getSoundSource(), .76f, 1.23f);
            aid(caster.position());
        }
    }

    private void moveSpirit(long age) {
        Vec3 forward = SpellEffects.horizontal(caster);
        Vec3 anchor = caster.position();
        double stride = age < 14 ? 1 + age * .19 : 1.9;
        Vec3 offset = forward.scale(stride);
        if (channeling && stage.ordinal() >= Stage.GUARD.ordinal() && !Boolean.TRUE.equals(shieldRoll)) {
            double angle = age * .065;
            offset = new Vec3(Math.cos(angle) * 3, 0, Math.sin(angle) * 3);
            if (threat != null && threat.isAlive() && threat.distanceToSqr(caster) <= stage.radius * stage.radius) {
                offset = threat.position().subtract(anchor).scale(.74);
            }
        }
        Vec3 next = anchor.add(offset).add(0, .18, 0);
        Vec3 eye = anchor.add(0, .8, 0);
        if (!level.hasChunkAt(BlockPos.containing(next)) || !SpellEffects.clearRay(level, caster, eye, next.add(0, .62, 0))) {
            next = anchor.add(0, .18, 0);
        }
        Vec3 current = spirit.position();
        Vec3 motion = next.subtract(current);
        if (motion.lengthSqr() > 16 * 16) current = anchor;
        next = current.add(next.subtract(current).scale(channeling ? .21 : .32));
        if (!level.hasChunkAt(BlockPos.containing(next))) return;
        float yaw = motion.horizontalDistanceSqr() < .02 ? caster.getYRot() : (float) Math.toDegrees(Math.atan2(-motion.x, motion.z));
        spirit.setPos(next);
        spirit.setYRot(yaw);
        if ((age & 1) == 0) {
            Vec3 trail = current.lerp(next, .45).add(0, .38, 0);
            SpellEffects.dust(level, trail, channeling ? ICE_BLUE : SILVER, .85f, channeling ? 5 : 3, .22);
            level.sendParticles(ParticleTypes.WHITE_ASH, trail.x, trail.y, trail.z, 2, .24, .25, .24, .008);
        }
    }

    private void pulse(Vec3 center, boolean opening) {
        Vec3 eye = center.add(0, .8, 0);
        Vec3 forward = SpellEffects.horizontal(caster);
        boolean fan = opening || stage == Stage.SPARK;
        PatronusWave.emit(level, center, caster.getYRot(), stage.radius, fan, opening);
        Dementor nearest = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (var target : level.getEntitiesOfClass(LivingEntity.class, SpellEffects.box(center, stage.radius, stage.radius, stage.radius),
                e -> e instanceof Dementor || e.getType().builtInRegistryHolder().is(EntityTypeTags.UNDEAD) && !SpellEffects.boss(e))) {
            Vec3 offset = target.position().subtract(center);
            double distance = offset.lengthSqr();
            if (target == caster || caster.isAlliedTo(target) || !SpellEffects.canAffect(caster, target)
                    || distance > stage.radius * stage.radius || fan && offset.dot(forward) < -1e-6
                    || !SpellEffects.clearRay(level, caster, eye, target.getBoundingBox().getCenter())) continue;
            if (target instanceof Dementor dementor) {
                dementor.repel(center, stage.fear);
                if (distance < nearestDistance) { nearest = dementor; nearestDistance = distance; }
            } else if (opening || stage.ordinal() >= Stage.BODY.ordinal()) {
                float damage = stage == Stage.SPARK ? 0 : 1 + Math.min(rank, 5) * .40f + Math.max(rank - 5, 0) * .05f;
                if (damage > 0) SpellEffects.damage(level, caster, target, damage);
                if (target.isAlive()) SpellEffects.push(center, target, .43 + stage.ordinal() * .16, .19);
            }
            if (channeling && stage == Stage.MASTER) boostThreat(target, center);
        }
        threat = nearest;
        if (!opening && stage.ordinal() >= Stage.GUARD.ordinal()) aid(center);
    }

    private void boostThreat(LivingEntity target, Vec3 center) {
        switch (form.gift()) {
            case CHARGE -> SpellEffects.push(center, target, 1.45, .35);
            case SLOW -> SpellEffects.potion(target, MobEffects.SLOWNESS, 55, 1);
            case SCOUT -> SpellEffects.potion(target, MobEffects.GLOWING, 65, 0);
            case CONFUSE -> SpellEffects.potion(target, MobEffects.WEAKNESS, 65, 1);
            case HUNT, LIGHT -> SpellEffects.damage(level, caster, target, 2.5);
            default -> { }
        }
    }

    private void aid(Vec3 center) {
        boolean useGift = stage == Stage.MASTER && level.getGameTime() >= nextGift;
        if (useGift) nextGift = level.getGameTime() + 80;
        for (ServerPlayer player : level.players()) {
            if (!SpellEffects.valid(player) || player != caster && !caster.isAlliedTo(player)
                    || player.distanceToSqr(center) > stage.radius * stage.radius
                    || !SpellEffects.clearRay(level, caster, center.add(0, .8, 0), player.getEyePosition())) continue;
            if (player.getTicksFrozen() > 0) player.setTicksFrozen(Math.max(0, player.getTicksFrozen() - 35));
            if (useGift) switch (form.gift()) {
                case MEND -> player.heal(3);
                case CLEANSE -> { player.heal(1); player.removeEffect(MobEffects.DARKNESS); player.removeEffect(MobEffects.WEAKNESS); }
                case GUARD -> SpellEffects.potion(player, MobEffects.ABSORPTION, 100, 1);
                case AGILITY -> { SpellEffects.potion(player, MobEffects.SPEED, 90, 0); SpellEffects.potion(player, MobEffects.JUMP_BOOST, 90, 0); }
                case SPEED -> SpellEffects.potion(player, MobEffects.SPEED, 90, 1);
                case WATER -> { SpellEffects.potion(player, MobEffects.WATER_BREATHING, 100, 0); SpellEffects.potion(player, MobEffects.DOLPHINS_GRACE, 100, 0); }
                default -> { }
            }
        }
    }

    boolean rescue(ServerPlayer player) {
        if (!channeling || stage != Stage.MASTER || form != PatronusForm.PHOENIX || !Combat.usePhoenixRescue(player)) return false;
        player.setHealth(Math.min(player.getMaxHealth(), 6));
        SpellEffects.potion(player, MobEffects.REGENERATION, 90, 0);
        level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.TOTEM_USE, player.getSoundSource(), .65f, .8f);
        player.sendOverlayMessage(Component.translatable("arcana.patronus.rebirth"));
        PatronusWave.emit(level, player.position(), player.getYRot(), 6, false, true);
        return true;
    }

    void discard() {
        stopChannel();
        if (spirit != null && !spirit.isRemoved()) spirit.discard();
    }

    private void arc(Vec3 center, Vec3 forward, double radius, boolean fan, int points) {
        for (int i = 0; i < points; i++) {
            double angle = i * (fan ? Math.PI / (points - 1) : 2 * Math.PI / points) - Math.PI / 2;
            Vec3 point = center.add(forward.yRot((float) angle).scale(radius)).add(0, .45 + (i % 3) * .16, 0);
            SpellEffects.dust(level, point, i % 3 == 0 ? ICE_BLUE : SILVER, .85f, 1, .065);
        }
    }
}
