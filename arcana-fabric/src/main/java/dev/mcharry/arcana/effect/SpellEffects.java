package dev.mcharry.arcana.effect;

import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.combat.SpellCatalog.Spell;
import dev.mcharry.arcana.effect.mixin.ItemEntityAccess;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Server-thread authority for spell consequences, including temporary state and its reversal. */
public final class SpellEffects {
    private static final Map<ServerLevel, SpellEffects> WORLDS = new IdentityHashMap<>();
    private static final Identifier SCALE = Identifier.fromNamespaceAndPath("arcana", "spell_scale");
    static final AttachmentType<Boolean> STONE_APPEARANCE = AttachmentRegistry.<Boolean>builder()
            .syncWith(ByteBufCodecs.BOOL, AttachmentSyncPredicate.all())
            .buildAndRegister(Identifier.fromNamespaceAndPath("arcana", "stone_appearance"));
    private static boolean initialized;
    private final ServerLevel level;
    private final Map<LivingEntity, Long> shields = new IdentityHashMap<>();
    private final Map<LivingEntity, Long> silence = new IdentityHashMap<>();
    private final Map<LivingEntity, Long> secrets = new IdentityHashMap<>();
    private final Map<LivingEntity, Long> mindWards = new IdentityHashMap<>();
    private final Map<Mob, Long> confused = new IdentityHashMap<>();
    private final Map<LivingEntity, Map<String, Long>> forgotten = new IdentityHashMap<>();
    private final Map<LivingEntity, Long> scales = new IdentityHashMap<>();
    private final Map<LivingEntity, Light> lights = new IdentityHashMap<>();
    private final Map<LivingEntity, Zone> zones = new IdentityHashMap<>();
    private final Map<LivingEntity, Bleed> bleeds = new IdentityHashMap<>();
    private final Map<LivingEntity, Pull> pulls = new IdentityHashMap<>();
    private final Map<LivingEntity, Signal> signals = new IdentityHashMap<>();
    private final Map<LivingEntity, Patronus> guardians = new IdentityHashMap<>();
    private final List<Wave> waves = new ArrayList<>();
    final SpellTerrain terrain;
    final SpellBodies bodies;
    final SpellFocus focus;

    private SpellEffects(ServerLevel level) {
        this.level = level;
        terrain = new SpellTerrain(level);
        bodies = new SpellBodies(level);
        focus = new SpellFocus(level);
    }

    public static void init() {
        if (initialized) return;
        initialized = true;
        SpellTerrain.init();
        ServerTickEvents.END_LEVEL_TICK.register(level -> {
            var effects = WORLDS.get(level);
            if (effects != null) effects.tick();
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, world) -> {
            var effects = WORLDS.get(world);
            if (effects != null && entity instanceof LivingEntity living) effects.clear(living);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (ServerLevel level : List.copyOf(WORLDS.keySet())) if (level.getServer() == server) shutdown(level);
        });
    }

    private static void shutdown(ServerLevel level) {
        var effects = WORLDS.get(level);
        if (effects == null) return;
        effects.terrain.shutdown();
        for (LivingEntity entity : List.copyOf(effects.scales.keySet())) effects.removeScale(entity);
        for (LivingEntity entity : List.copyOf(effects.lights.keySet())) effects.extinguish(entity);
        for (LivingEntity entity : List.copyOf(effects.guardians.keySet())) effects.clearGuardian(entity);
        effects.bodies.shutdown();
        effects.focus.shutdown();
        WORLDS.remove(level);
    }

    static SpellEffects state(ServerLevel level) { return WORLDS.computeIfAbsent(level, SpellEffects::new); }
    static SpellEffects existing(Entity entity) { return entity.level() instanceof ServerLevel world ? WORLDS.get(world) : null; }

    public static boolean originalAi(Mob mob) {
        var e = existing(mob);
        return e != null && e.bodies.ownsAiOverride(mob);
    }

    public static boolean redirectProxyDamage(ServerLevel level, LivingEntity shell, DamageSource source, float amount) {
        var e = existing(level);
        var target = e == null ? null : e.bodies.alias(shell);
        if (!(source.getEntity() instanceof LivingEntity attacker) || !canAffect(attacker, target)) return false;
        return target.hurtServer(level, source, amount);
    }
    static SpellEffects existing(ServerLevel level) { return WORLDS.get(level); }

    public static boolean silenced(LivingEntity entity, String id) {
        var e = existing(entity);
        if (e == null) return false;
        return e.active(e.silence, entity) || e.bodies.restrained(entity)
                || id != null && e.forgotten.getOrDefault(entity, Map.of()).getOrDefault(id, 0L) > e.level.getGameTime();
    }

    public static boolean blocked(ServerLevel level, LivingEntity target, LivingEntity caster, String id) {
        var e = existing(level);
        var spell = SpellCatalog.get(id);
        boolean absorbed = e != null && spell != null && spell.delivery() == SpellCatalog.Delivery.BOLT
                && allowed(caster, target) && e.consumeShield(target);
        if (absorbed && target instanceof ServerPlayer player) ArcanaNet.hudHint(player, "盔甲护身挡下魔法", false);
        return absorbed;
    }

    /** The legacy blast/elemental tile change occurs even if a shield stops the incoming bolt. */
    public static void blockedTerrainImpact(ServerLevel level, LivingEntity caster, String id, int rank, Vec3 impact) {
        if (impact != null && valid(caster) && caster.level() == level) {
            state(level).terrain.affect(caster, id, impact, Math.clamp(rank, 1, SpellCatalog.MAX_RANK));
        }
    }

    public static LivingEntity resolveTarget(Entity hit) {
        if (hit == null) return null;
        var e = existing(hit);
        return e == null ? hit instanceof LivingEntity living ? living : null : e.bodies.resolve(hit);
    }

    public static boolean isProxy(Entity entity) {
        var e = existing(entity);
        return e != null && e.bodies.isProxy(entity);
    }

    public static boolean hideFrom(Entity entity, ServerPlayer viewer) {
        var e = existing(entity);
        return e != null && e.bodies.hideFrom(entity, viewer);
    }

    public static boolean hasStoneAppearance(LivingEntity entity) {
        return ((AttachmentTarget) entity).hasAttached(STONE_APPEARANCE);
    }

    public static boolean restrained(LivingEntity entity) {
        var e = existing(entity);
        return e != null && e.bodies.restrained(entity);
    }

    public static boolean compelled(LivingEntity entity) {
        var e = existing(entity);
        return e != null && e.bodies.compelled(entity);
    }

    public static boolean suppressTarget(Mob mob) {
        var e = existing(mob);
        return e != null && (e.bodies.restrained(mob) || e.active(e.confused, mob));
    }

    public static double liftRange(int rank) { return SpellFocus.liftRange(rank); }

    public static void launchFocus(ServerPlayer player, int rank, double range, double speed) {
        if (player.level() instanceof ServerLevel level) state(level).focus.launch(player, rank, range, speed);
    }

    public static void focus(ServerPlayer player, int action) {
        var e = existing(player);
        if (e != null) e.focus.action(player, action);
    }

    public static void apply(ServerLevel level, LivingEntity caster, String id, int rank, LivingEntity target, Vec3 impact) {
        Spell spell = SpellCatalog.get(id);
        if (spell == null || !valid(caster) || caster.level() != level) return;
        if (target != null && !allowed(caster, target)) target = null;
        Vec3 point = impact == null ? caster.getEyePosition().add(caster.getViewVector(1).scale(.8)) : impact;
        state(level).apply(caster, spell, Math.clamp(rank, 1, SpellCatalog.MAX_RANK), target, point);
    }

    private void apply(LivingEntity caster, Spell spell, int rank, LivingEntity target, Vec3 point) {
        int ticks = spell.duration(rank);
        if (spell.delivery() == SpellCatalog.Delivery.BOLT) {
            bolt(caster, spell, rank, target, point, ticks);
            return;
        }
        switch (spell.id()) {
            case "liberacorpus" -> {
                LivingEntity subject = target == null ? caster : target;
                if (subject == caster || canAffect(caster, subject)) {
                    focus.releaseTarget(subject);
                    subject.removeEffect(MobEffects.LEVITATION);
                    potion(subject, MobEffects.SLOW_FALLING, ticks, 0);
                }
            }
            case "protego" -> mark(shields, caster, ticks);
            case "expecto_patronum" -> {
                summonGuardian(caster, rank, ticks, spell.color());
                potion(caster, MobEffects.ABSORPTION, ticks, rank >= 10 ? 1 : 0);
            }
            case "fidelius_charm" -> mark(secrets, caster, ticks);
            case "protego_totalum" -> zones.put(caster, new Zone(caster.position(), until(ticks), spell.color()));
            case "alohomora" -> terrain.openDoor(caster, point, spell.range(), ticks);
            case "lumos" -> lights.computeIfAbsent(caster, k -> new Light(spell.color()));
            case "nox" -> extinguish(caster);
            case "accio" -> accio(caster, rank);
            case "accio_broom" -> {
                if (caster instanceof ServerPlayer player && !ArcanaBroom.recall(player)) tell(caster, "附近没有你放置的可召回扫帚");
            }
            case "wingardium_leviosa" -> {
                if (caster instanceof ServerPlayer player) focus.prepareLift(player, target, rank, ticks, point);
                else if (target instanceof Mob && canAffect(caster, target)) potion(target, MobEffects.LEVITATION, ticks, 0);
            }
            case "reparo" -> repair(caster, rank);
            case "scourgify" -> clean(caster);
            case "aguamenti" -> {
                caster.setRemainingFireTicks(0);
                double radius = SpellTerrain.waterRadius(rank);
                for (var entity : level.getEntitiesOfClass(LivingEntity.class, box(point, radius, radius, radius))) {
                    if (entity.getBoundingBox().getCenter().distanceToSqr(point) <= radius * radius) entity.setRemainingFireTicks(0);
                }
                if (target != null) target.setRemainingFireTicks(0);
                terrain.affect(caster, spell.id(), point, rank);
            }
            case "legilimens" -> inspectMind(caster, target);
            case "occlumency" -> mark(mindWards, caster, ticks);
            case "homenum_revelio" -> reveal(caster, rank, spell.color());
            case "specialis_revelio" -> inspectItem(caster);
            case "engorgio" -> resize(caster, target, 1.55, ticks);
            case "reducio" -> resize(caster, target, .58, ticks);
            case "diminuendo" -> resize(caster, caster, .75, ticks);
            case "avifors" -> transform(caster, target, EntityTypes.PARROT, ticks);
            case "draconifors" -> transform(caster, target, EntityTypes.PHANTOM, ticks);
            case "ducklifors" -> transform(caster, target, EntityTypes.CHICKEN, ticks);
            case "animagus" -> {
                bodies.disguise(caster, EntityTypes.FOX, ticks);
                potion(caster, MobEffects.SPEED, ticks, 0);
            }
            case "cistem_aperio" -> terrain.openChest(caster, point, spell.range());
            case "periculum" -> signals.put(caster, new Signal(caster.getEyePosition(), until(Math.clamp(ticks, 10, 38)), spell.color()));
            default -> throw new IllegalStateException("Missing spell effect: " + spell.id());
        }
    }

    private void bolt(LivingEntity caster, Spell spell, int rank, LivingEntity target, Vec3 point, int ticks) {
        String id = spell.id();
        double amount = spell.damage(rank);
        terrain.affect(caster, id, point, rank);
        if (target == null) {
            if (id.equals("reducto")) burst(caster, point, null, 2.8, amount * .35, 0);
            if (id.equals("confringo")) burst(caster, point, null, 2.6, amount * .45, ticks / 2);
            return;
        }
        if (!canAffect(caster, target)) return;
        if (id.equals("reducto") && bodies.petrified(target)) {
            int previous = target.getInvulnerableTime();
            target.setInvulnerableTime(0);
            var type = level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(DamageTypes.GENERIC_KILL);
            target.hurtServer(level, new DamageSource(type, caster, caster), 1_000_000);
            if (!target.isAlive()) bodies.shatter(target);
            else target.setInvulnerableTime(Math.max(previous, target.getInvulnerableTime()));
            return;
        }
        amount *= protectionFactor(target);
        if (id.equals("avada_kedavra")) {
            if (rank == SpellCatalog.MAX_RANK) amount = Math.max(amount, 1_000_000);
            else if (!(target instanceof ServerPlayer) && !boss(target)) amount = Math.max(amount, target.getHealth() + target.getAbsorptionAmount() + 1);
        } else if (id.equals("arania_exumai") && target instanceof Spider) amount *= 1.6;
        strike(level, caster, target, amount);
        if (!target.isAlive()) return;
        switch (id) {
            case "basic", "avada_kedavra", "diffindo" -> { /* only direct damage */ }
            case "crucio" -> {
                potion(target, MobEffects.WEAKNESS, ticks, 1);
                if (caster instanceof ServerPlayer player) focus.hit(player, target, rank);
                else bleed(caster, target, ticks, amount * .25);
            }
            case "imperio" -> {
                if (bodies.compel(caster, target, rank, ticks)) focus.clearCaster(target);
            }
            case "stupefy" -> {
                potion(target, MobEffects.BLINDNESS, ticks, 0);
                potion(target, MobEffects.SLOWNESS, ticks, 3);
            }
            case "petrificus_totalus" -> {
                if (bodies.stone(target, ticks)) focus.clearCaster(target);
            }
            case "reducto" -> {
                push(caster.position(), target, .85, .4);
                burst(caster, target.position(), target, 2.8, amount * .35, 0);
            }
            case "confringo" -> {
                ignite(target, ticks);
                burst(caster, target.position(), target, 2.6, amount * .45, ticks / 2);
            }
            case "levicorpus" -> potion(target, MobEffects.LEVITATION, ticks, (rank - 1) / 4);
            case "sectumsempra" -> bleed(caster, target, ticks, amount * .22);
            case "rictusempra" -> {
                potion(target, MobEffects.NAUSEA, ticks, 0);
                potion(target, MobEffects.SLOWNESS, ticks, 1);
            }
            case "expelliarmus" -> {
                push(caster.position(), target, .9, .25);
                mark(silence, target, ticks);
                if (rank >= 14) disarm(target);
            }
            case "impedimenta" -> potion(target, MobEffects.SLOWNESS, ticks, 3);
            case "incendio" -> ignite(target, ticks);
            case "obliviate" -> forget(target, rank, ticks);
            case "arania_exumai" -> push(caster.position(), target, target instanceof Spider ? 1.5 : .75, .25);
            case "flipendo" -> push(caster.position(), target, 1.65, .42);
            default -> throw new IllegalStateException("Missing bolt effect: " + id);
        }
    }

    public static boolean damage(ServerLevel level, LivingEntity caster, LivingEntity target, double amount) {
        var e = existing(level);
        return strike(level, caster, target, amount * (e == null || target == null ? 1 : e.protectionFactor(target)));
    }

    private static boolean strike(ServerLevel level, LivingEntity caster, LivingEntity target, double amount) {
        return amount > 0 && caster.level() == level && canAffect(caster, target)
                && target.hurtServer(level, level.damageSources().indirectMagic(caster, caster), (float) amount);
    }

    private void burst(LivingEntity caster, Vec3 where, LivingEntity except, double radius, double amount, int fire) {
        for (var target : level.getEntitiesOfClass(LivingEntity.class, box(where, radius, radius, radius))) {
            if (target == except || !allowed(caster, target) || target.distanceToSqr(where) > radius * radius
                    || !caster.hasLineOfSight(target) || consumeShield(target)) continue;
            if (damage(level, caster, target, amount) && target.isAlive()) {
                push(where, target, .72, .32);
                if (fire > 0) ignite(target, fire);
            }
        }
    }

    private boolean consumeShield(LivingEntity target) { return active(shields, target) && shields.remove(target) != null; }

    private double protectionFactor(LivingEntity target) {
        for (var zone : zones.values()) {
            if (zone.until > level.getGameTime() && target.distanceToSqr(zone.center) <= 25) return .6;
        }
        return 1;
    }

    private void bleed(LivingEntity caster, LivingEntity target, int ticks, double amount) {
        if (ticks >= 20) bleeds.put(target, new Bleed(caster, until(ticks), amount));
    }

    private void forget(LivingEntity target, int rank, int ticks) {
        if (target instanceof ServerPlayer player) {
            var known = new ArrayList<>(Combat.known(player));
            known.removeIf(id -> SpellCatalog.get(id) == null || id.equals("basic"));
            Collections.shuffle(known);
            int count = Math.min(known.size(), 2 + (rank - 1) / 5);
            if (count > 0 && ticks > 0) {
                var locked = forgotten.computeIfAbsent(target, k -> new HashMap<>());
                for (String id : known.subList(0, count)) locked.merge(id, until(ticks), Math::max);
            }
            double drain = Combat.drainMana(player, Combat.maxMana(player) * Math.clamp(.12 + (rank - 1) * .0045, 0, .65));
            tell(player, String.format(Locale.ROOT, "一忘皆空 · 封锁 %d 项技能 · 蓝量 −%.1f", count, drain));
        } else if (target instanceof Mob mob && ticks > 0) {
            mark(confused, mob, ticks);
            mob.setTarget(null);
            mob.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
        }
    }

    private void disarm(LivingEntity target) {
        focus.clearCaster(target);
        Combat.cancelChant(target);
        EquipmentSlot slot;
        if (!target.getMainHandItem().isEmpty()) slot = EquipmentSlot.MAINHAND;
        else if (!target.getOffhandItem().isEmpty()) slot = EquipmentSlot.OFFHAND;
        else return;
        var dropped = target.spawnAtLocation(level, target.getItemBySlot(slot).copy(), .7f);
        if (dropped != null) {
            dropped.setPickUpDelay(target instanceof ServerPlayer ? 30 : 35);
            target.setItemSlot(slot, ItemStack.EMPTY);
            tell(target, "武器被击落");
        }
    }

    private void accio(LivingEntity caster, int rank) {
        double range = Math.min(16, 5 + rank);
        AABB bounds = caster.getBoundingBox().inflate(range, 5, range);
        int count = 0;
        for (var item : level.getEntitiesOfClass(ItemEntity.class, bounds, e -> itemAllowed(caster, e) && caster.hasLineOfSight(e))) {
            if (++count > 32) break;
            var vector = caster.getEyePosition().subtract(item.position());
            if (vector.lengthSqr() > .25) velocity(item, vector.normalize().scale(.85));
        }
        if (rank >= 12) {
            level.getEntitiesOfClass(Mob.class, bounds, mob -> mob instanceof Enemy && canAffect(caster, mob)
                            && caster.hasLineOfSight(mob) && !boss(mob)).stream()
                    .sorted(Comparator.comparingDouble(caster::distanceToSqr)).limit(rank >= 18 ? 4 : 2)
                    .forEach(mob -> pulls.put(mob, new Pull(caster, until(12 + rank / 2))));
        }
    }

    static boolean itemAllowed(LivingEntity caster, ItemEntity item) {
        var access = (ItemEntityAccess) item;
        UUID owner = access.arcana$pickupTarget();
        return item.isAlive() && access.arcana$pickupDelay() < 32767 && (owner == null || owner.equals(caster.getUUID()));
    }

    private static void repair(LivingEntity caster, int rank) {
        var item = caster.getOffhandItem();
        if (!item.isDamaged()) { tell(caster, "副手需要拿着有耐久损耗的物品。"); return; }
        item.setDamageValue(Math.max(0, item.getDamageValue() - Math.max(1, (int) Math.ceil(item.getMaxDamage() * (.12 + rank * .035)))));
    }

    private static void clean(LivingEntity caster) {
        caster.setRemainingFireTicks(0);
        caster.setTicksFrozen(0);
        for (var type : List.of(MobEffects.POISON, MobEffects.WITHER, MobEffects.NAUSEA, MobEffects.BLINDNESS,
                MobEffects.DARKNESS, MobEffects.WEAKNESS, MobEffects.SLOWNESS)) caster.removeEffect(type);
    }

    private void inspectMind(LivingEntity caster, LivingEntity target) {
        if (!(target instanceof ServerPlayer player)) { tell(caster, "请瞄准玩家。"); return; }
        if (active(secrets, player) || active(mindWards, player)) { tell(caster, "目标的意识受到保护。"); return; }
        tell(caster, player.getName().getString() + " · 蓝量 " + (int) Combat.mana(player) + " · 已习得技能 " + Combat.known(player).size());
    }

    private void reveal(LivingEntity caster, int rank, int color) {
        int range = 10 + rank * 2;
        var matches = new ArrayList<String>();
        for (var player : level.players()) {
            if (player == caster || !valid(player) || active(secrets, player) || player.distanceToSqr(caster) > range * range) continue;
            var pos = player.blockPosition();
            dust(level, player.position().add(0, .58, 0), color, .65f, 15, .35);
            matches.add(player.getName().getString() + " (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")");
        }
        tell(caster, matches.isEmpty() ? "附近没有可探测的玩家。" : String.join("  ·  ", matches));
    }

    private void inspectItem(LivingEntity caster) {
        var item = caster.getOffhandItem();
        if (item.isEmpty()) { tell(caster, "请在副手拿着待检查物品。"); return; }
        UUID owner = ArcanaItems.wandOwner(item);
        if (owner != null) {
            var online = level.getServer().getPlayerList().getPlayer(owner);
            tell(caster, "魔杖归属 " + (online == null ? owner : online.getName().getString()));
        }
        var enchants = item.get(DataComponents.ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) enchants = item.get(DataComponents.STORED_ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) { tell(caster, "副手物品没有附魔。"); return; }
        tell(caster, String.join(" · ", enchants.entrySet().stream().map(entry -> entry.getKey().unwrapKey()
                .map(key -> key.identifier().getPath()).orElse("?") + " " + entry.getIntValue()).toList()));
    }

    private void resize(LivingEntity caster, LivingEntity subject, double multiplier, int ticks) {
        if (subject == null) { tell(caster, "请瞄准要改变体型的玩家或生物。"); return; }
        if (caster != subject && !canAffect(caster, subject)) return;
        var attribute = subject.getAttribute(Attributes.SCALE);
        if (attribute == null) return;
        attribute.removeModifier(SCALE);
        attribute.addTransientModifier(new AttributeModifier(SCALE, multiplier - 1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        scales.put(subject, until(ticks));
    }

    private void removeScale(LivingEntity target) {
        var attribute = target.getAttribute(Attributes.SCALE);
        if (attribute != null) attribute.removeModifier(SCALE);
    }

    private void transform(LivingEntity caster, LivingEntity target, EntityType<? extends Mob> type, int ticks) {
        if (target == null) { tell(caster, "请瞄准要变形的玩家或生物。"); return; }
        if (canAffect(caster, target)) bodies.disguise(target, type, ticks);
    }

    private void summonGuardian(LivingEntity caster, int rank, int ticks, int color) {
        clearGuardian(caster);
        double scale = 1 + (rank - 1) * .045;
        Mob guardian = bodies.guardian(guardianPosition(caster, scale), scale);
        if (guardian != null) guardians.put(caster, new Patronus(guardian, level.getGameTime(), until(ticks), scale, 7 + (rank - 1) * .4, color));
    }

    private Vec3 guardianPosition(LivingEntity caster, double scale) {
        Vec3 origin = caster.position();
        Vec3 forward = horizontal(caster);
        for (double distance = 2.05 + (scale - 1) * .83; distance >= .45; distance -= .4) {
            var point = origin.add(forward.scale(distance));
            if (SpellTerrain.loaded(level, point) && clearRay(level, caster, origin.add(0, .5, 0), point.add(0, .5, 0))) return point;
        }
        return origin;
    }

    private void clearGuardian(LivingEntity caster) {
        Patronus previous = guardians.remove(caster);
        if (previous != null) bodies.removeProxy(previous.mob);
    }

    private boolean advanceWave(Wave wave, long now) {
        long age = now - wave.started;
        if (age > 12 || !valid(wave.caster) || wave.caster.level() != level) return true;
        if (age % 2 != 0) return false;
        double radius = Math.max(.65, wave.range * age / 12);
        double previous = age <= 2 ? 0 : wave.range * (age - 2) / 12;
        Vec3 crest = wave.origin.add(0, .75, 0);
        for (int i = -6; i <= 6; i++) {
            double angle = i * Math.PI / 12;
            var spot = crest.add(wave.forward.yRot((float) angle).scale(radius));
            dust(level, spot, wave.color, .95f, 2, .04);
        }
        for (var target : level.getEntitiesOfClass(LivingEntity.class, box(wave.origin, radius, 2.5, radius))) {
            if (!(target instanceof Enemy || target instanceof ServerPlayer) || !canAffect(wave.caster, target)
                    || wave.hit.contains(target.getUUID())) continue;
            Vec3 offset = target.position().subtract(wave.origin).multiply(1, 0, 1);
            double distance = offset.length();
            if (offset.dot(wave.forward) < -1e-8 || distance < previous || distance > radius
                    || !clearRay(level, wave.caster, crest, target.getBoundingBox().getCenter())) continue;
            wave.hit.add(target.getUUID());
            if (damage(level, wave.caster, target, 1) && target.isAlive()) push(wave.origin, target, 1.15, .30);
        }
        return false;
    }

    private void extinguish(LivingEntity caster) {
        var light = lights.remove(caster);
        if (light == null || light.nightVision == null) return;
        var effect = caster.getEffect(MobEffects.NIGHT_VISION);
        long expected = 240 - (level.getGameTime() - light.appliedAt);
        if (effect == light.nightVision && effect.getAmplifier() == 0 && expected > 0
                && Math.abs(effect.getDuration() - expected) <= 3) caster.removeEffect(MobEffects.NIGHT_VISION);
    }

    private boolean advanceSignal(Signal signal, long now) {
        if (!SpellTerrain.loaded(level, signal.pos)) return true;
        Vec3 next = signal.pos.add(0, .73, 0);
        if (now >= signal.until || level.isOutsideBuildHeight(net.minecraft.core.BlockPos.containing(next))
                || level.clip(new ClipContext(signal.pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
                        net.minecraft.world.phys.shapes.CollisionContext.empty())).getType() != HitResult.Type.MISS) {
            bodies.signal(signal.pos, signal.color);
            return true;
        }
        for (int step = 1; step <= 3; step++) dust(level, signal.pos.lerp(next, step / 3.0), signal.color, 1.32f, 3, .04);
        level.sendParticles(ParticleTypes.FIREWORK, next.x, next.y, next.z, 2, .02, .05, .02, .025);
        signal.pos = next;
        return false;
    }

    private void tick() {
        long now = level.getGameTime();
        bodies.tick(now);
        focus.tick(now);
        terrain.tick(now);
        for (var timed : List.of(shields, silence, secrets, mindWards)) timed.entrySet().removeIf(e -> e.getValue() <= now || !validHere(e.getKey()));
        confused.entrySet().removeIf(e -> {
            if (e.getValue() <= now || !validHere(e.getKey())) return true;
            if (e.getKey().getTarget() != null) e.getKey().setTarget(null);
            e.getKey().getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
            return false;
        });
        forgotten.entrySet().removeIf(e -> {
            e.getValue().values().removeIf(until -> until <= now);
            return !validHere(e.getKey()) || e.getValue().isEmpty();
        });
        scales.entrySet().removeIf(e -> {
            if (e.getValue() > now && validHere(e.getKey())) return false;
            removeScale(e.getKey());
            return true;
        });
        for (var caster : List.copyOf(guardians.keySet())) {
            var pet = guardians.get(caster);
            if (now > pet.until || !validHere(caster) || !pet.mob.isAlive()) { clearGuardian(caster); continue; }
            if (now > pet.started && (now - pet.started) % 40 == 0) {
                waves.add(new Wave(caster, caster.position(), horizontal(caster), pet.range, pet.color, now));
            }
            if (now % 4 == 0) {
                var point = guardianPosition(caster, pet.scale);
                pet.mob.setPos(point);
                pet.mob.setYRot(caster.getYRot());
                pet.mob.setYHeadRot(caster.getYRot());
                dust(level, point.add(0, pet.mob.getBbHeight() * .5, 0), pet.color, .8f, 10, .34 * pet.scale);
            }
        }
        waves.removeIf(wave -> advanceWave(wave, now));
        if (now % 2 == 0) pulls.entrySet().removeIf(e -> {
            var target = e.getKey(); var pull = e.getValue();
            if (now >= pull.until || !validHere(pull.caster) || !canAffect(pull.caster, target) || !pull.caster.hasLineOfSight(target)) return true;
            var delta = pull.caster.position().subtract(target.position());
            if (delta.lengthSqr() <= 1.4 * 1.4) return true;
            velocity(target, delta.normalize().scale(Math.min(delta.length() * .34, 1.2)));
            return false;
        });
        for (var target : List.copyOf(bleeds.keySet())) {
            var bleed = bleeds.get(target);
            if (now > bleed.until || !validHere(bleed.caster) || !canAffect(bleed.caster, target)) { bleeds.remove(target); continue; }
            if (now % 20 == 0) {
                damage(level, bleed.caster, target, bleed.amount);
                dust(level, target.position().add(0, .4, 0), 0x800000, .9f, 6, .25);
            }
        }
        for (var caster : List.copyOf(lights.keySet())) {
            var light = lights.get(caster);
            if (!validHere(caster) || caster instanceof ServerPlayer player && !ArcanaItems.isWand(player.getMainHandItem())) {
                extinguish(caster);
                continue;
            }
            if (now % 5 == 0) dust(level, caster.getEyePosition().add(caster.getViewVector(1).scale(.67)).add(0, -.3, 0), light.color, 1.1f, 3, .045);
            if ((now % 40 == 0 || !light.started) && !caster.hasEffect(MobEffects.NIGHT_VISION)) {
                light.nightVision = new MobEffectInstance(MobEffects.NIGHT_VISION, 240, 0, false, false, true);
                light.appliedAt = now;
                caster.addEffect(light.nightVision);
            }
            light.started = true;
        }
        zones.values().removeIf(zone -> {
            if (now >= zone.until || !SpellTerrain.loaded(level, zone.center)) return true;
            if (now % 10 == 0) for (int i = 0; i < 24; i++) {
                double angle = 2 * Math.PI * i / 24;
                dust(level, zone.center.add(5 * Math.cos(angle), .2, 5 * Math.sin(angle)), zone.color, .8f, 2, .04);
            }
            return false;
        });
        signals.values().removeIf(signal -> advanceSignal(signal, now));
    }

    private void clear(LivingEntity target) {
        shields.remove(target); silence.remove(target); secrets.remove(target); mindWards.remove(target); confused.remove(target);
        forgotten.remove(target); bleeds.remove(target); pulls.remove(target);
        if (scales.remove(target) != null) removeScale(target);
        extinguish(target);
        clearGuardian(target);
        bodies.clear(target);
        focus.clearCaster(target);
        focus.releaseTarget(target);
    }

    private boolean validHere(LivingEntity entity) { return valid(entity) && entity.level() == level; }
    private long until(int ticks) { return level.getGameTime() + ticks; }
    private <T extends LivingEntity> boolean active(Map<T, Long> map, T entity) { return map.getOrDefault(entity, 0L) > level.getGameTime(); }
    private <T extends LivingEntity> void mark(Map<T, Long> map, T entity, int ticks) { if (ticks > 0) map.merge(entity, until(ticks), Math::max); }

    static boolean valid(LivingEntity entity) {
        return entity != null && entity.isAlive() && !isProxy(entity)
                && (!(entity instanceof ServerPlayer player) || !player.isSpectator() && !player.hasDisconnected());
    }

    static boolean allowed(LivingEntity caster, LivingEntity target) {
        if (caster == target || !valid(caster) || !valid(target) || caster.level() != target.level()) return false;
        return !(caster instanceof ServerPlayer player && target instanceof ServerPlayer opponent)
                || ((ServerLevel) caster.level()).isPvpAllowed() && player.canHarmPlayer(opponent);
    }

    static boolean canAffect(LivingEntity caster, LivingEntity target) {
        return allowed(caster, target) && !target.isPermanentlyInvulnerable() && (!(target instanceof ServerPlayer player) || !player.isCreative());
    }

    static boolean boss(Entity target) {
        return target.getType() == EntityTypes.WITHER || target.getType() == EntityTypes.WARDEN || target.getType() == EntityTypes.ENDER_DRAGON;
    }

    static void potion(LivingEntity target, Holder<MobEffect> type, int ticks, int amplifier) {
        if (ticks > 0) target.addEffect(new MobEffectInstance(type, ticks, amplifier, false, true, true));
    }

    static void ignite(LivingEntity target, int ticks) { if (ticks > 0) target.setRemainingFireTicks(Math.max(target.getRemainingFireTicks(), ticks)); }
    static void velocity(Entity subject, Vec3 movement) { subject.setDeltaMovement(movement); subject.needsSync = true; }
    static void push(Vec3 from, LivingEntity target, double speed, double up) {
        var horizontal = target.position().subtract(from).multiply(1, 0, 1);
        if (horizontal.lengthSqr() > .01) horizontal = horizontal.normalize().scale(speed);
        velocity(target, new Vec3(horizontal.x, up, horizontal.z));
    }

    static Vec3 horizontal(LivingEntity entity) {
        double yaw = Math.toRadians(entity.getYRot());
        return new Vec3(-Math.sin(yaw), 0, Math.cos(yaw));
    }

    static boolean clearRay(ServerLevel level, Entity context, Vec3 start, Vec3 end) {
        return level.clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, context)).getType() == HitResult.Type.MISS;
    }

    static AABB box(Vec3 center, double x, double y, double z) {
        return new AABB(center.x - x, center.y - y, center.z - z, center.x + x, center.y + y, center.z + z);
    }

    static void dust(ServerLevel level, Vec3 at, int color, float size, int count, double spread) {
        level.sendParticles(new DustParticleOptions(color, size), at.x, at.y, at.z, count, spread, spread, spread, 0);
    }

    static void tell(LivingEntity to, String text) {
        if (to instanceof ServerPlayer player) player.sendSystemMessage(Component.literal("[星辉] " + text));
    }
    private record Zone(Vec3 center, long until, int color) {}
    private record Bleed(LivingEntity caster, long until, double amount) {}
    private record Pull(LivingEntity caster, long until) {}
    private record Patronus(Mob mob, long started, long until, double scale, double range, int color) {}
    private static final class Wave {
        final LivingEntity caster; final Vec3 origin, forward; final double range; final int color; final long started;
        final Set<UUID> hit = new HashSet<>();
        Wave(LivingEntity caster, Vec3 origin, Vec3 forward, double range, int color, long started) {
            this.caster = caster; this.origin = origin; this.forward = forward; this.range = range; this.color = color; this.started = started;
        }
    }
    private static final class Light {
        final int color; boolean started; long appliedAt; MobEffectInstance nightVision;
        Light(int color) { this.color = color; }
    }
    private static final class Signal {
        Vec3 pos; final long until; final int color;
        Signal(Vec3 pos, long until, int color) { this.pos = pos; this.until = until; this.color = color; }
    }
}
