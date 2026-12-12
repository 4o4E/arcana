package dev.mcharry.arcana.combat;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.mcharry.arcana.book.BookProfile;
import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.combat.CombatData.Profile;
import dev.mcharry.arcana.combat.SpellCatalog.Delivery;
import dev.mcharry.arcana.combat.SpellCatalog.Spell;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.entity.PatronusForm;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.visual.SpellVisuals;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Server-owned casts, projectile simulation, and spell duels. No combat outcomes come from packets. */
public final class Combat {
    private static final int CHANT_TICKS = 20;
    private static final int ATTRACT_TICKS = 20;
    private static final int MAX_BOLTS = 256;
    private static final int MAX_BOLTS_PER_CASTER = 6;
    private static final double EPSILON = 1e-6;
    private static final double BASIC_COLLISION_RADIUS = .48;
    private static final double SPELL_CLASH_RADIUS = 2;
    private static final double ASSIST_RANGE = CombatMath.ASSIST_RANGE;
    private static final Set<String> AIM_CLASH = Set.of("engorgio", "reducio", "avifors", "draconifors", "ducklifors",
            "legilimens", "wingardium_leviosa");
    private static final Map<MinecraftServer, Session> SERVERS = new IdentityHashMap<>();

    private Combat() {}

    public static void init() {
        SpellCatalog.basic();
        ServerTickEvents.END_SERVER_TICK.register(server -> session(server).tick());
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Session session = SERVERS.remove(server);
            if (session != null) session.close();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            Session session = SERVERS.get(server);
            if (session != null) session.disconnect(handler.player);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((caster, source) -> {
            if (caster.level() instanceof ServerLevel level) {
                Session session = SERVERS.get(level.getServer());
                if (session != null) session.cancelFinisher(caster);
            }
        });
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, damage) -> !SpellEffects.reviveWithPatronus(entity, source));
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            Session session = SERVERS.get(origin.getServer());
            if (session != null) session.cancelFinisher(player);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            var rank = argument("rank", IntegerArgumentType.integer(1, SpellCatalog.MAX_RANK))
                    .executes(ctx -> unlock(ctx, EntityArgument.getPlayer(ctx, "player"), IntegerArgumentType.getInteger(ctx, "rank")));
            var player = argument("player", EntityArgument.player())
                    .executes(ctx -> unlock(ctx, EntityArgument.getPlayer(ctx, "player"), 0)).then(rank);
            var spell = argument("spell", StringArgumentType.word())
                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(SpellCatalog.all().stream().map(Spell::id), builder))
                    .executes(ctx -> unlock(ctx, ctx.getSource().getPlayerOrException(), 0)).then(player);
            dispatcher.register(literal("arcana").then(literal("unlock")
                    .requires(source -> source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)).then(spell)));
            var form = argument("form", StringArgumentType.word())
                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                            Arrays.stream(PatronusForm.values()).map(PatronusForm::id), builder))
                    .executes(ctx -> setPatronus(ctx, ctx.getSource().getPlayerOrException()))
                    .then(argument("player", EntityArgument.player()).executes(ctx -> setPatronus(ctx, EntityArgument.getPlayer(ctx, "player"))));
            dispatcher.register(literal("arcana").then(literal("patronus")
                    .then(literal("show").executes(ctx -> {
                        ServerPlayer who = ctx.getSource().getPlayerOrException();
                        return showPatronus(ctx.getSource(), who);
                    }))
                    .then(literal("set").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)).then(form))));
        });
    }

    private static int showPatronus(CommandSourceStack source, ServerPlayer player) {
        PatronusForm form = patronus(player);
        source.sendSuccess(() -> Component.translatable("arcana.patronus.assigned", form.title()), false);
        return 1;
    }

    private static int setPatronus(CommandContext<CommandSourceStack> context, ServerPlayer who) {
        String id = StringArgumentType.getString(context, "form");
        PatronusForm form = PatronusForm.byId(id);
        if (form == null) {
            context.getSource().sendFailure(Component.translatable("arcana.patronus.unknown", id));
            return 0;
        }
        CombatData data = CombatData.get(who.level().getServer());
        data.profile(who.getUUID()).patronus = form;
        data.setDirty();
        SpellEffects.dismissPatronus(who);
        return showPatronus(context.getSource(), who);
    }

    public static PatronusForm patronus(LivingEntity caster) {
        if (!(caster instanceof ServerPlayer player)) return PatronusForm.initial(caster.getUUID());
        CombatData data = CombatData.get(player.level().getServer());
        Profile profile = data.profile(player.getUUID());
        if (profile.patronus == null) {
            profile.patronus = PatronusForm.initial(player.getUUID());
            data.setDirty();
        }
        return profile.patronus;
    }

    public static boolean usePhoenixRescue(ServerPlayer player) {
        CombatData data = CombatData.get(player.level().getServer());
        long now = player.level().getServer().overworld().getGameTime();
        var cooldowns = data.profile(player.getUUID()).cooldowns;
        String key = "patronus_phoenix_rescue";
        if (cooldowns.getOrDefault(key, 0L) > now) return false;
        cooldowns.put(key, now + 6000);
        data.setDirty();
        return true;
    }

    private static int unlock(CommandContext<CommandSourceStack> context, ServerPlayer player, int rank) {
        String id = StringArgumentType.getString(context, "spell");
        Spell spell = SpellCatalog.get(id);
        if (spell == null || spell == SpellCatalog.basic()) {
            context.getSource().sendFailure(Component.literal("未知法术：" + id));
            return 0;
        }
        boolean changed = rank == 0 ? learn(player, id) : session(player.level().getServer()).setRank(player, spell, rank);
        if (!changed) {
            context.getSource().sendFailure(Component.literal("法术已达到该等级或上限"));
            return 0;
        }
        int newRank = profile(player).ranks.get(id);
        context.getSource().sendSuccess(() -> Component.literal(player.getName().getString() + " 已习得 " + spell.name() + " Lv." + newRank), true);
        return 1;
    }

    public static void cast(ServerPlayer player, String id) {
        Spell spell = SpellCatalog.get(id);
        if (spell == null || spell == SpellCatalog.basic() || !holdingWand(player)) return;
        Session session = session(player.level().getServer());
        int rank = profile(player).ranks.getOrDefault(id, 0);
        if (rank > 0) session.begin(player, spell, rank);
        else session.notice(player, "尚未习得 " + spell.name());
    }

    public static void basic(ServerPlayer player) {
        if (holdingWand(player)) session(player.level().getServer()).begin(player, SpellCatalog.basic(), 1);
    }

    public static void qte(ServerPlayer player, long match, int round, int key, long sequence, boolean down) {
        long now = System.nanoTime();
        Session session = session(player.level().getServer());
        Clash clash = session.byCaster.get(player.getUUID());
        if (clash == null || clash.id != match || !clash.valid()) return;
        int side = clash.a.caster == player ? 0 : clash.b.caster == player ? 1 : -1;
        if (side < 0) return;
        // Apply any earlier dummy presses before a player can reach the winning position.
        clash.simulateNpc(now);
        clash.rounds.submit(side, round, key, sequence, down, now);
    }

    public static void focus(ServerPlayer player, int action) {
        if (action == 1 || action >= 0 && action <= ArcanaNet.Focus.HEARTBEAT && valid(player) && holdingWand(player)
                && !isClashing(player) && !session(player.level().getServer()).chants.containsKey(player.getUUID())
                && !SpellEffects.silenced(player, "focus")) SpellEffects.focus(player, action);
    }

    public static boolean canChannelPatronus(ServerPlayer player) {
        return valid(player) && holdingWand(player) && !isClashing(player) && !SpellEffects.silenced(player, "expecto_patronum")
                && !SpellEffects.silenced(player, "focus") && !session(player.level().getServer()).chants.containsKey(player.getUUID());
    }

    public static void sync(ServerPlayer player) {
        if (player.hasDisconnected()) return;
        ArcanaNet.state(player, known(player), mana(player), maxMana(player));
        SpellBook.sync(player);
    }

    public static BookProfile spellBookProfile(ServerPlayer player) {
        return profile(player).spellBook;
    }

    public static boolean learn(ServerPlayer player, String id) {
        Spell spell = SpellCatalog.get(id);
        if (spell == null || spell == SpellCatalog.basic()) return false;
        return session(player.level().getServer()).setRank(player, spell, profile(player).ranks.getOrDefault(id, 0) + 1);
    }

    public static void castNpc(LivingEntity caster, String id, int rank) {
        Spell spell = SpellCatalog.get(id);
        if (spell == null || caster instanceof ServerPlayer || !(caster.level() instanceof ServerLevel level)) return;
        session(level.getServer()).begin(caster, spell, Math.clamp(rank, 1, SpellCatalog.MAX_RANK));
    }

    public static boolean isClashing(LivingEntity caster) {
        if (!(caster.level() instanceof ServerLevel level)) return false;
        Session session = SERVERS.get(level.getServer());
        return session != null && session.byCaster.containsKey(caster.getUUID());
    }

    public static void cancelChant(LivingEntity caster) {
        if (caster.level() instanceof ServerLevel level) {
            Session session = SERVERS.get(level.getServer());
            if (session != null) session.endChant(caster, true);
        }
    }

    public static double mana(ServerPlayer player) { return profile(player).mana; }
    public static double maxMana(ServerPlayer player) { return CombatData.MAX_MANA; }
    public static List<String> known(ServerPlayer player) {
        Map<String, Integer> ranks = profile(player).ranks;
        return SpellCatalog.all().stream().map(Spell::id).filter(ranks::containsKey).toList();
    }

    public static double drainMana(ServerPlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) return 0;
        Session session = session(player.level().getServer());
        double drained = Math.min(amount, profile(player).mana);
        if (drained > 0) session.spend(player, drained);
        return drained;
    }

    public static boolean trySpendMana(ServerPlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0 || profile(player).mana < amount) return false;
        session(player.level().getServer()).spend(player, amount);
        return true;
    }

    private static Profile profile(ServerPlayer player) {
        return CombatData.get(player.level().getServer()).profile(player.getUUID());
    }

    private static Session session(MinecraftServer server) { return SERVERS.computeIfAbsent(server, Session::new); }
    private static boolean holdingWand(LivingEntity caster) { return ArcanaItems.isWand(caster.getMainHandItem()); }

    private static boolean valid(LivingEntity caster) {
        return caster.isAlive() && !caster.isRemoved() && !caster.isSpectator()
                && (!(caster instanceof ServerPlayer player) || !player.hasDisconnected());
    }

    private static boolean available(LivingEntity caster, Spell spell) {
        return valid(caster) && (!(caster instanceof ServerPlayer) || holdingWand(caster))
                && (!(caster instanceof TrainingDummy dummy) || !dummy.isPaused())
                && !SpellEffects.silenced(caster, spell.id());
    }

    private static boolean allowed(LivingEntity caster, LivingEntity target) {
        if (target == caster || caster.level() != target.level() || !valid(target)) return false;
        if (caster instanceof ServerPlayer first && target instanceof ServerPlayer second) {
            return first.level().isPvpAllowed() && first.canHarmPlayer(second);
        }
        return !caster.isAlliedTo(target);
    }

    private static Vec3 hand(LivingEntity caster) { return SpellVisuals.muzzle(caster); }

    private static final class Session {
        private final MinecraftServer server;
        private final Map<UUID, Chant> chants = new HashMap<>();
        private final Map<UUID, Clash> byCaster = new HashMap<>();
        private final Map<UUID, NpcState> npcs = new HashMap<>();
        private final Map<UUID, CombatMath.Combo> combos = new HashMap<>();
        private final Map<UUID, Finisher> finishers = new LinkedHashMap<>();
        private final Map<UUID, Long> notices = new HashMap<>();
        private final List<Projectile> projectiles = new ArrayList<>();
        private final List<Clash> clashes = new ArrayList<>();
        private final List<Strike> strikes = new ArrayList<>();
        private final RandomGenerator random = RandomGenerator.getDefault();
        private final RandomGenerator motionRandom = RandomGenerator.getDefault();
        private long clock;
        private long nextMatch = random.nextLong();

        Session(MinecraftServer server) { this.server = server; }
        long now() { return server.overworld().getGameTime(); }
        CombatData data() { return CombatData.get(server); }

        boolean setRank(ServerPlayer player, Spell spell, int rank) {
            Profile p = profile(player);
            if (rank < 1 || rank > SpellCatalog.MAX_RANK || p.ranks.getOrDefault(spell.id(), 0) >= rank) return false;
            p.ranks.put(spell.id(), rank);
            data().setDirty();
            sync(player);
            return true;
        }

        void spend(ServerPlayer player, double amount) {
            if (amount <= 0) return;
            Profile p = profile(player);
            p.mana = Math.max(0, p.mana - amount);
            p.lastSpend = now();
            data().setDirty();
            sync(player);
        }

        void notice(LivingEntity caster, String text) {
            if (!(caster instanceof ServerPlayer player) || player.hasDisconnected()) return;
            if (clock - notices.getOrDefault(player.getUUID(), -100L) < 10) return;
            notices.put(player.getUUID(), clock);
            message(player, text);
        }

        void begin(LivingEntity caster, Spell spell, int rank) {
            UUID id = caster.getUUID();
            if (!available(caster, spell) || chants.containsKey(id) || byCaster.containsKey(id)) return;
            Finisher finisher = finishers.get(id);
            // World time may reach the cooldown boundary before END_SERVER_TICK retires the animation.
            if (finisher != null && (finisher.timing.pending() || now() < finisher.worldEnd)) return;
            if (!ready(caster, spell)) return;
            if (finisher != null) finishers.remove(id);
            if (caster instanceof ServerPlayer player && ArcanaItems.wandOwner(player.getMainHandItem()) == null) {
                ArcanaItems.setWandOwner(player.getMainHandItem(), id);
                player.getInventory().setChanged();
            }
            if (spell == SpellCatalog.basic() || spell.id().equals("accio_broom")) {
                release(caster, spell, rank);
                return;
            }
            if (caster instanceof ServerPlayer player) SpellEffects.focus(player, 1);
            chants.put(id, new Chant(caster, (ServerLevel) caster.level(), spell, rank, caster.getMainHandItem().copy(), clock));
            SpellVisuals.chant(caster, spell.id(), 0);
            ArcanaNet.motion(caster, spell.id(), CHANT_TICKS, -1);
        }

        boolean ready(LivingEntity caster, Spell spell) {
            double balance;
            long end;
            if (caster instanceof ServerPlayer player) {
                Profile p = profile(player);
                end = p.cooldowns.getOrDefault(spell.id(), 0L);
                balance = p.mana;
            } else {
                NpcState npc = npcs.computeIfAbsent(caster.getUUID(), ignored -> new NpcState(caster));
                end = npc.ready;
                balance = caster instanceof TrainingDummy ? Double.POSITIVE_INFINITY : npc.mana;
            }
            long remaining = end - now();
            if (remaining > 0) {
                if (spell != SpellCatalog.basic()) notice(caster, spell.name() + " 冷却中 · " + ((remaining + 19) / 20) + " 秒");
                return false;
            }
            if (balance + EPSILON < spell.mana()) {
                notice(caster, "蓝量不足");
                return false;
            }
            if (spell.delivery() == Delivery.BOLT && !hasProjectileSlot(caster)) {
                notice(caster, "场上魔法弹过多");
                return false;
            }
            return true;
        }

        boolean hasProjectileSlot(LivingEntity caster) {
            long reserved = finishers.values().stream().filter(finisher -> finisher.timing.pending()).count();
            if (projectiles.size() + reserved >= MAX_BOLTS) return false;
            Finisher own = finishers.get(caster.getUUID());
            int available = MAX_BOLTS_PER_CASTER - (own != null && own.timing.pending() ? 1 : 0);
            return projectiles.stream().filter(bolt -> !bolt.removed && bolt.caster == caster).limit(available).count() < available;
        }

        boolean commit(LivingEntity caster, Spell spell, int rank) {
            if (caster instanceof ServerPlayer player) {
                if (spell.id().equals("imperio")) {
                    Vec3 eye = player.getEyePosition();
                    Hit aim = traceLoaded((ServerLevel) player.level(), player, eye,
                            eye.add(player.getLookAngle().normalize().scale(spell.range())), .22, ClipContext.Block.COLLIDER, true);
                    if (SpellEffects.possessionConflict(player, aim.target)) return false;
                    if (profile(player).mana <= spell.mana()) {
                        notice(player, "蓝量不足");
                        return false;
                    }
                }
                profile(player).cooldowns.put(spell.id(), now() + spell.cooldown(rank));
                data().setDirty();
                spend(player, spell.mana());
            } else {
                NpcState npc = npcs.get(caster.getUUID());
                if (caster instanceof TrainingDummy dummy) {
                    if (!dummy.spendMana(spell.mana())) return false;
                    npc.ready = now() + 80;
                } else {
                    npc.mana = Math.max(0, npc.mana - spell.mana());
                    if (spell.mana() > 0) npc.lastSpend = now();
                    npc.ready = now() + spell.cooldown(rank);
                }
            }
            return true;
        }

        void release(LivingEntity caster, Spell spell, int rank) {
            if (!ready(caster, spell) || !commit(caster, spell, rank)) {
                ArcanaNet.motion(caster, spell.id(), 0, -1);
                return;
            }
            ServerLevel level = (ServerLevel) caster.level();
            int combo = -1;
            if (spell == SpellCatalog.basic()) {
                var sequence = combos.getOrDefault(caster.getUUID(), CombatMath.Combo.INITIAL);
                combo = sequence.index(clock);
                combos.put(caster.getUUID(), sequence.advance(clock));
                if (combo == 3) {
                    startFinisher(caster, level, spell, rank);
                    return;
                }
            }
            Vec3 start = caster.getEyePosition();
            Vec3 look = caster.getLookAngle().normalize();
            if (spell == SpellCatalog.basic()) look = assist(caster, level, start, look, spell);
            ArcanaNet.motion(caster, spell.id(), spell == SpellCatalog.basic() ? spell.cooldown(rank) : 8, combo);
            if (spell.delivery() == Delivery.BOLT) {
                if (caster instanceof ServerPlayer player && spell.id().equals("crucio")) {
                    SpellEffects.launchFocus(player, rank, spell.range(), spell.speed());
                }
                projectiles.add(new Projectile(caster, level, spell, rank, start, look));
                SpellVisuals.cast(caster, spell.id());
            } else if (spell.delivery() == Delivery.AIM) {
                double range = spell.id().equals("wingardium_leviosa") ? SpellEffects.liftRange(rank) : spell.range();
                Hit hit = traceLoaded(level, caster, start, start.add(look.scale(range)), .08, ClipContext.Block.OUTLINE);
                if (hit.target != null && AIM_CLASH.contains(spell.id())
                        && intercept(new Projectile(caster, level, spell, rank, start, look), hit.target, hit.point)) return;
                SpellVisuals.instant(caster, spell.id(), hit.point, hit.actual);
                SpellEffects.apply(level, caster, spell.id(), rank, hit.target, hit.point);
            } else {
                SpellVisuals.instant(caster, spell.id(), start);
                SpellEffects.apply(level, caster, spell.id(), rank, caster, start);
            }
        }

        void startFinisher(LivingEntity caster, ServerLevel level, Spell spell, int rank) {
            ItemStack wand = caster.getMainHandItem();
            int slot = caster instanceof ServerPlayer player ? player.getInventory().getSelectedSlot() : -1;
            int variant = motionRandom.nextInt(2);
            finishers.put(caster.getUUID(), new Finisher(caster, level, spell, rank, wand, wand.copy(), slot, variant,
                    now() + FinisherTiming.DURATION, new FinisherTiming(clock)));
            ArcanaNet.finisherMotion(caster, FinisherTiming.DURATION, variant);
        }

        void finisherTick() {
            for (var iterator = finishers.values().iterator(); iterator.hasNext();) {
                Finisher finisher = iterator.next();
                LivingEntity caster = finisher.caster;
                boolean valid = finisher.valid() && (!finisher.timing.pending() || !byCaster.containsKey(caster.getUUID()));
                switch (finisher.timing.step(clock, valid)) {
                    case WAIT -> { }
                    case LAUNCH -> {
                        // Aim is the current gameplay view at release. The rendered spin never turns the entity or camera.
                        Vec3 start = caster.getEyePosition();
                        Vec3 look = assist(caster, finisher.level, start, caster.getLookAngle().normalize(), finisher.spell);
                        launchFinisher(caster, finisher.level, finisher.spell, finisher.rank, start, look);
                    }
                    case FINISH -> iterator.remove();
                    case CANCEL -> {
                        iterator.remove();
                        stopFinisher(finisher);
                    }
                }
            }
        }

        void launchFinisher(LivingEntity caster, ServerLevel level, Spell spell, int rank, Vec3 start, Vec3 look) {
            projectiles.add(new Projectile(caster, level, spell, rank, start, look));
            SpellVisuals.cast(caster, spell.id());
        }

        void cancelFinisher(LivingEntity caster) {
            Finisher finisher = finishers.get(caster.getUUID());
            if (finisher != null && finisher.caster == caster) {
                finishers.remove(caster.getUUID());
                stopFinisher(finisher);
            }
        }

        void stopFinisher(Finisher finisher) {
            combos.remove(finisher.caster.getUUID());
            if (finisher.caster.level() == finisher.level) ArcanaNet.finisherMotion(finisher.caster, 0, finisher.variant);
        }

        Vec3 assist(LivingEntity caster, ServerLevel level, Vec3 eye, Vec3 look, Spell spell) {
            Vec3 preferred = null;
            double soonest = Double.POSITIVE_INFINITY;
            for (Projectile other : projectiles) {
                if (other.removed || other.spell != SpellCatalog.basic() || other.level != level || !valid(other.caster)
                        || !allowed(caster, other.caster) || !CombatMath.headOn(eye, look, other.pos, other.direction)
                        || eye.distanceToSqr(other.pos) > ASSIST_RANGE * ASSIST_RANGE) continue;
                double time = CombatMath.interceptTime(other.pos.subtract(eye), other.direction.scale(other.spell.speed()), spell.speed());
                if (!(time > 0 && time < soonest && time * other.spell.speed() < other.spell.range() - other.distance)) continue;
                Vec3 intercept = other.pos.add(other.direction.scale(other.spell.speed() * time));
                Vec3 towards = CombatMath.assistDirection(look, intercept.subtract(eye));
                if (towards == null || !visible(level, caster, eye, other.pos)
                        || !visible(level, caster, eye, intercept) || !visible(level, other.caster, other.pos, intercept)) continue;
                soonest = time;
                preferred = towards;
            }
            if (preferred != null) return preferred;
            Vec3 end = eye.add(look.scale(ASSIST_RANGE));
            double best = Double.NEGATIVE_INFINITY;
            for (Entity entity : level.getEntitiesOfClass(Entity.class, new AABB(eye, end).inflate(1.5), Combat::hittable)) {
                LivingEntity target = SpellEffects.resolveTarget(entity);
                if (target == null || !allowed(caster, target)) continue;
                Vec3 point = entity.getBoundingBox().getCenter();
                Vec3 towards = CombatMath.assistDirection(look, point.subtract(eye));
                if (towards == null) continue;
                double score = look.dot(towards) - point.distanceTo(eye) * .0003;
                if (score > best && visible(level, caster, eye, point)) {
                    best = score;
                    preferred = towards;
                }
            }
            return preferred == null ? look : preferred;
        }

        void endChant(LivingEntity caster, boolean interrupted) {
            Chant chant = chants.get(caster.getUUID());
            if (chant == null || chant.caster != caster) return;
            chants.remove(caster.getUUID());
            SpellVisuals.endChant(caster);
            if (interrupted && valid(caster) && caster.level() == chant.level) {
                ArcanaNet.motion(caster, chant.spell.id(), 0, -1);
                notice(caster, "吟唱中断");
            }
        }

        boolean validChant(Chant chant) {
            LivingEntity caster = chant.caster;
            return caster.level() == chant.level && available(caster, chant.spell)
                    && (!(caster instanceof ServerPlayer player) || ItemStack.isSameItemSameComponents(chant.wand, player.getMainHandItem())
                        && profile(player).ranks.getOrDefault(chant.spell.id(), 0) >= chant.rank);
        }

        boolean intercept(Projectile incoming, LivingEntity target, Vec3 point) {
            if (incoming.spell == SpellCatalog.basic() || !(target instanceof ServerPlayer) || !available(incoming.caster, incoming.spell)
                    || byCaster.containsKey(target.getUUID()) || byCaster.containsKey(incoming.caster.getUUID())
                    || !allowed(incoming.caster, target) || !allowed(target, incoming.caster) || target.isPermanentlyInvulnerable()) return false;
            Chant chant = chants.get(target.getUUID());
            if (chant == null || !validChant(chant) || !ready(target, chant.spell) || !commit(target, chant.spell, chant.rank)) return false;
            endChant(target, false);
            ArcanaNet.motion(target, chant.spell.id(), 8, -1);
            SpellVisuals.cast(target, chant.spell.id());
            Vec3 other = hand(target);
            Projectile reply = new Projectile(target, chant.level, chant.spell, chant.rank, other, point.subtract(other).normalize());
            startClash(incoming, reply, point, other);
            return true;
        }

        void impact(Projectile shot, Vec3 point, LivingEntity target) {
            if (target != null && shot.spell.id().equals("imperio") && shot.caster instanceof ServerPlayer player
                    && SpellEffects.possessionConflict(player, target)) {
                // The target may have mounted or entered another session during flight. Only undo this cast.
                Profile p = profile(player);
                if (p.cooldowns.remove(shot.spell.id(), shot.paidUntil)) {
                    p.mana = Math.min(CombatData.MAX_MANA, p.mana + shot.spell.mana());
                    data().setDirty();
                    sync(player);
                }
                return;
            }
            if (target != null && intercept(shot, target, point)) return;
            if (target != null && SpellEffects.blocked(shot.level, target, shot.caster, shot.spell.id())) {
                if (shot.spell != SpellCatalog.basic()) {
                    SpellEffects.blockedTerrainImpact(shot.level, shot.caster, shot.spell.id(), shot.rank, point);
                }
                SpellVisuals.shield(shot.level, point, shot.direction);
                return;
            }
            SpellVisuals.impact(shot.level, shot.spell.id(), point, shot.direction);
            if (shot.spell == SpellCatalog.basic()) {
                if (target != null) SpellEffects.damage(shot.level, shot.caster, target, shot.spell.damage());
            } else {
                SpellEffects.apply(shot.level, shot.caster, shot.spell.id(), shot.rank, target, point);
            }
        }

        void startClash(Projectile a, Projectile b, Vec3 pointA, Vec3 pointB) {
            a.remove();
            b.remove();
            Clash match = new Clash(++nextMatch, a, b, pointA, pointB, clock, random);
            clashes.add(match);
            for (Projectile shot : List.of(a, b)) {
                byCaster.put(shot.caster.getUUID(), match);
                endChant(shot.caster, true);
                if (shot.caster instanceof ServerPlayer player) SpellEffects.focus(player, 1);
                message(shot.caster, "魔法相吸 · 按提示方向键推进");
            }
        }

        void matchTick() {
            for (var iterator = clashes.iterator(); iterator.hasNext();) {
                Clash match = iterator.next();
                boolean valid = match.valid();
                if (valid && match.tick(clock, System.nanoTime())) continue;
                iterator.remove();
                finish(match, valid);
            }
        }

        void finish(Clash match, boolean completed) {
            for (Projectile shot : List.of(match.a, match.b)) {
                byCaster.remove(shot.caster.getUUID(), match);
                if (shot.caster instanceof TrainingDummy dummy) dummy.afterClash();
            }
            match.send(false);
            SpellVisuals.endClash(match.a.level, match);
            SpellVisuals.endBolt(match.a.level, match.a);
            SpellVisuals.endBolt(match.b.level, match.b);
            int score = completed ? match.rounds.score() : 0;
            if (score == 0) {
                String text = completed ? "对波平局" : "对波中断";
                message(match.a.caster, text);
                message(match.b.caster, text);
                return;
            }
            Projectile winner = score > 0 ? match.a : match.b;
            LivingEntity loser = score > 0 ? match.b.caster : match.a.caster;
            strikes.add(new Strike(winner, loser, match.center()));
            SpellVisuals.cast(winner.caster, winner.spell.id());
            ArcanaNet.motion(winner.caster, winner.spell.id(), 8, -1);
            message(winner.caster, "对波胜利");
            message(loser, "对波失败");
        }

        void tick() {
            clock++;
            for (Chant chant : List.copyOf(chants.values())) {
                long age = clock - chant.start;
                if (!validChant(chant) || byCaster.containsKey(chant.caster.getUUID())) endChant(chant.caster, true);
                else if (age >= CHANT_TICKS) {
                    endChant(chant.caster, false);
                    release(chant.caster, chant.spell, chant.rank);
                } else if (age % 2 == 0) SpellVisuals.chant(chant.caster, chant.spell.id(), (double) age / CHANT_TICKS);
            }
            matchTick();
            strikes.removeIf(strike -> {
                if (strike.tick()) return false;
                SpellVisuals.endBolt(strike.shot.level, strike);
                return true;
            });
            finisherTick();
            projectileTick();
            if (clock % 20 == 0) regenerate();
        }

        void regenerate() {
            long tick = now();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!valid(player) || chants.containsKey(player.getUUID()) || byCaster.containsKey(player.getUUID())) continue;
                Profile p = profile(player);
                if (p.mana < CombatData.MAX_MANA && tick - p.lastSpend >= CombatData.REGEN_DELAY) {
                    p.mana = Math.min(CombatData.MAX_MANA, p.mana + CombatData.REGEN_AMOUNT);
                    data().setDirty();
                    sync(player);
                }
            }
            npcs.values().removeIf(npc -> {
                if (!Combat.valid(npc.entity)) return true;
                UUID id = npc.entity.getUUID();
                if (byCaster.containsKey(id) || chants.containsKey(id) || npc.ready > tick) return false;
                if (tick - npc.lastSpend >= CombatData.REGEN_DELAY) npc.mana = Math.min(CombatData.MAX_MANA, npc.mana + CombatData.REGEN_AMOUNT);
                return npc.mana >= CombatData.MAX_MANA;
            });
        }

        void projectileTick() {
            for (Projectile shot : projectiles) if (!shot.prepare()) shot.remove();
            var pairs = new ArrayList<Contact>();
            for (int i = 0; i < projectiles.size(); i++) {
                Projectile a = projectiles.get(i);
                if (a.removed) continue;
                for (int j = i + 1; j < projectiles.size(); j++) {
                    Projectile b = projectiles.get(j);
                    Contact contact = Contact.between(a, b);
                    if (contact != null) pairs.add(contact);
                }
            }
            pairs.sort(Comparator.comparingDouble(Contact::time));
            for (Contact contact : pairs) {
                Projectile a = contact.a;
                Projectile b = contact.b;
                if (a.removed || b.removed) continue;
                if (a.spell == SpellCatalog.basic()) {
                    a.remove();
                    b.remove();
                    Vec3 center = contact.pointA.lerp(contact.pointB, .5);
                    SpellVisuals.basicCancel(a.level, center, a.direction);
                } else if (available(a.caster, a.spell) && available(b.caster, b.spell)
                        && !byCaster.containsKey(a.caster.getUUID()) && !byCaster.containsKey(b.caster.getUUID())) {
                    startClash(a, b, contact.pointA, contact.pointB);
                }
            }
            for (Projectile shot : projectiles) {
                if (shot.removed) continue;
                Vec3 next = shot.hit.point;
                double delta = shot.pos.distanceTo(next);
                SpellVisuals.bolt(shot.level, shot, shot.spell.id(), shot.pos, next, shot.handOffset, shot.distance, shot.age++);
                shot.pos = next;
                shot.distance += delta;
                if (shot.hit.actual) impact(shot, next, shot.hit.target);
                else if (shot.distance + EPSILON >= shot.spell.range() && shot.spell.id().equals("imperio")
                        && shot.caster instanceof ServerPlayer player) SpellEffects.possessionMiss(player);
                if (shot.hit.actual || shot.distance + EPSILON >= shot.spell.range()) shot.remove();
            }
            projectiles.removeIf(shot -> shot.removed);
        }

        void disconnect(ServerPlayer player) {
            UUID id = player.getUUID();
            cancelFinisher(player);
            endChant(player, true);
            Clash clash = byCaster.get(id);
            if (clash != null) {
                clashes.remove(clash);
                finish(clash, false);
            }
            projectiles.removeIf(shot -> {
                if (shot.caster != player) return false;
                shot.remove();
                return true;
            });
            combos.remove(id);
            notices.remove(id);
        }

        void close() {
            finishers.clear();
            for (Chant chant : List.copyOf(chants.values())) endChant(chant.caster, false);
            for (Clash match : clashes) finish(match, false);
            for (Projectile shot : projectiles) shot.remove();
            for (Strike strike : strikes) SpellVisuals.endBolt(strike.shot.level, strike);
        }
    }

    private static void message(LivingEntity caster, String text) {
        if (caster instanceof ServerPlayer player && !player.hasDisconnected()) player.sendSystemMessage(Component.literal(text), true);
    }

    private record Chant(LivingEntity caster, ServerLevel level, Spell spell, int rank, ItemStack wand, long start) {}

    private record Finisher(LivingEntity caster, ServerLevel level, Spell spell, int rank, ItemStack wand,
                            ItemStack snapshot, int slot, int variant, long worldEnd, FinisherTiming timing) {
        boolean valid() {
            return caster.level() == level && available(caster, spell)
                    && (!(caster instanceof ServerPlayer player) || player.getInventory().getSelectedSlot() == slot
                        && player.getMainHandItem() == wand && ItemStack.isSameItemSameComponents(wand, snapshot));
        }
    }

    static final class FinisherTiming {
        static final int DURATION = 8;
        private static final int RELEASE = 6;
        enum Step { WAIT, LAUNCH, FINISH, CANCEL }

        private final long start;
        private boolean pending = true;
        private Step end;

        FinisherTiming(long start) { this.start = start; }
        boolean pending() { return pending; }

        Step step(long tick, boolean valid) {
            if (end != null) return end;
            long age = tick - start;
            if (!valid || age >= DURATION) {
                pending = false;
                return end = valid ? Step.FINISH : Step.CANCEL;
            }
            if (pending && age == RELEASE) {
                pending = false;
                return Step.LAUNCH;
            }
            return Step.WAIT;
        }
    }

    private static final class NpcState {
        final LivingEntity entity;
        double mana = CombatData.MAX_MANA;
        long ready;
        long lastSpend = -CombatData.REGEN_DELAY;
        NpcState(LivingEntity entity) { this.entity = entity; }
    }

    private static final class Projectile {
        final LivingEntity caster;
        final ServerLevel level;
        final Spell spell;
        final int rank;
        final Vec3 direction;
        final Vec3 handOffset;
        final long paidUntil;
        Vec3 pos;
        Vec3 movement;
        Hit hit;
        double duration;
        double distance;
        int age;
        boolean removed;

        Projectile(LivingEntity caster, ServerLevel level, Spell spell, int rank, Vec3 start, Vec3 direction) {
            this.caster = caster;
            this.level = level;
            this.spell = spell;
            this.rank = rank;
            this.pos = start;
            this.direction = direction;
            this.handOffset = SpellVisuals.handOffset(caster, direction);
            this.paidUntil = spell.id().equals("imperio") && caster instanceof ServerPlayer player
                    ? profile(player).cooldowns.getOrDefault(spell.id(), -1L) : -1L;
        }

        boolean prepare() {
            if (removed || !valid(caster) || caster.level() != level || distance + EPSILON >= spell.range()
                    || direction.lengthSqr() < EPSILON) return false;
            movement = direction.scale(spell.speed());
            Vec3 end = pos.add(direction.scale(Math.min(spell.speed(), spell.range() - distance)));
            if (!loaded(level, pos, end)) return false;
            hit = trace(level, caster, pos, end, .22, ClipContext.Block.COLLIDER, spell.id().equals("imperio"));
            duration = pos.distanceTo(hit.point) / spell.speed();
            return true;
        }

        void remove() {
            if (removed) return;
            removed = true;
            SpellVisuals.endBolt(level, this);
        }

        Vec3 at(double time) { return pos.add(movement.scale(time)); }
    }

    private record Contact(Projectile a, Projectile b, double time, Vec3 pointA, Vec3 pointB) {
        static Contact between(Projectile a, Projectile b) {
            if (b.removed || a.level != b.level || a.caster == b.caster
                    || (a.spell == SpellCatalog.basic()) != (b.spell == SpellCatalog.basic())) return null;
            boolean basic = a.spell == SpellCatalog.basic();
            double radius = basic ? BASIC_COLLISION_RADIUS : SPELL_CLASH_RADIUS;
            double bound = radius + a.spell.speed() + b.spell.speed();
            if (a.pos.distanceToSqr(b.pos) > bound * bound || !allowed(a.caster, b.caster) || !allowed(b.caster, a.caster)) return null;
            if (basic && !CombatMath.headOn(a.pos, a.direction, b.pos, b.direction)) return null;
            Vec3 separation = a.pos.subtract(b.pos);
            Vec3 movement = a.movement.subtract(b.movement);
            double limit = Math.min(a.duration, b.duration);
            double time = CombatMath.contactTime(separation, movement, radius, limit);
            if (Double.isNaN(time)) return null;
            Vec3 pointA = a.at(time);
            Vec3 pointB = b.at(time);
            if (!visible(a.level, a.caster, pointA, pointB)) {
                time = CombatMath.closestTime(separation, movement, limit);
                pointA = a.at(time);
                pointB = b.at(time);
                if (pointA.distanceToSqr(pointB) > radius * radius || !visible(a.level, a.caster, pointA, pointB)) return null;
            }
            return new Contact(a, b, time, pointA, pointB);
        }
    }

    private static final class Clash {
        private static final long CLOCK_INTERVAL_NANOS = 500_000_000L;

        final long id;
        final Projectile a;
        final Projectile b;
        final Vec3 contactA;
        final Vec3 contactB;
        final long start;
        final ClashRounds rounds;
        private long lastClock;
        private int shownScore;

        Clash(long id, Projectile a, Projectile b, Vec3 contactA, Vec3 contactB, long start, RandomGenerator random) {
            this.id = id;
            this.a = a;
            this.b = b;
            this.contactA = contactA;
            this.contactB = contactB;
            this.start = start;
            this.rounds = new ClashRounds(random);
        }

        boolean valid() {
            return a.caster.level() == a.level && b.caster.level() == a.level
                    && available(a.caster, a.spell) && available(b.caster, b.spell)
                    && allowed(a.caster, b.caster) && allowed(b.caster, a.caster)
                    && a.caster.distanceToSqr(b.caster) <= 96 * 96;
        }

        Vec3 center() { return hand(a.caster).lerp(hand(b.caster), .5 + .44 * rounds.progress()); }

        boolean tick(long tick, long now) {
            long age = tick - start;
            if (age <= ATTRACT_TICKS) {
                if (age % 2 == 0) {
                    Vec3 center = center();
                    SpellVisuals.converge(a.level, a, a.spell.id(), contactA, center, (double) age / ATTRACT_TICKS);
                    SpellVisuals.converge(b.level, b, b.spell.id(), contactB, center, (double) age / ATTRACT_TICKS);
                }
                return true;
            }
            simulateNpc(now);
            boolean changed = rounds.advance(now);
            if (rounds.finished()) {
                if (shownScore != rounds.score()) showBeams(age);
                return false;
            }
            if (changed) {
                if (rounds.index() == 0) {
                    SpellVisuals.endBolt(a.level, a);
                    SpellVisuals.endBolt(b.level, b);
                }
                send(true);
            }
            if (changed || now - lastClock >= CLOCK_INTERVAL_NANOS) sendClock(System.nanoTime());
            if (changed || shownScore != rounds.score() || age % 2 == 0) showBeams(age);
            return true;
        }

        void simulateNpc(long now) {
            if (!(a.caster instanceof ServerPlayer)) rounds.simulateNpc(0, now);
            if (!(b.caster instanceof ServerPlayer)) rounds.simulateNpc(1, now);
        }

        private void showBeams(long age) {
            shownScore = rounds.score();
            SpellVisuals.clash(a.level, this, a.spell.id(), b.spell.id(),
                    hand(a.caster), hand(b.caster), center(), (int) (age - ATTRACT_TICKS));
        }

        void send(boolean active) {
            sendSide(a.caster, active, rounds.progress());
            sendSide(b.caster, active, -rounds.progress());
        }

        void sendSide(LivingEntity caster, boolean active, float progress) {
            if (caster instanceof ServerPlayer player && !player.hasDisconnected()) {
                ArcanaNet.qte(player, id, Math.max(0, rounds.index()), rounds.key(), active ? ClashRounds.WINDOW_TICKS : 0, progress, active);
            }
        }

        private void sendClock(long now) {
            lastClock = now;
            long remaining = rounds.remainingNanos(now);
            sendClockSide(a.caster, remaining);
            sendClockSide(b.caster, remaining);
        }

        private void sendClockSide(LivingEntity caster, long remaining) {
            if (caster instanceof ServerPlayer player && !player.hasDisconnected()) {
                ArcanaNet.qteClock(player, id, rounds.index(), remaining);
            }
        }
    }

    private static final class Strike {
        final Projectile shot;
        final LivingEntity target;
        final Vec3 start;
        final Vec3 contact;
        final int inward;
        final int outward;
        Vec3 prev;
        int age;

        Strike(Projectile shot, LivingEntity target, Vec3 contact) {
            this.shot = shot;
            this.target = target;
            this.start = this.prev = hand(shot.caster);
            this.contact = contact;
            this.inward = travel(start, contact);
            this.outward = travel(contact, target.getBoundingBox().getCenter());
        }

        private static int travel(Vec3 from, Vec3 to) { return Math.clamp((int) Math.ceil(from.distanceTo(to) / 2.4), 1, 7); }

        boolean tick() {
            if (!available(shot.caster, shot.spell) || shot.caster.level() != shot.level || !allowed(shot.caster, target)) return false;
            age++;
            Vec3 point = age <= inward ? start.lerp(contact, (double) age / inward)
                    : contact.lerp(target.getBoundingBox().getCenter(), (double) (age - inward) / outward);
            if (!visible(shot.level, shot.caster, prev, point)) return false;
            SpellVisuals.clashStrike(shot.level, this, shot.spell.id(), prev, point);
            Vec3 direction = point.subtract(prev).normalize();
            prev = point;
            if (age < inward + outward) return true;
            if (SpellEffects.blocked(shot.level, target, shot.caster, shot.spell.id())) SpellVisuals.shield(shot.level, point, direction);
            else {
                SpellEffects.damage(shot.level, shot.caster, target, shot.spell.damage(shot.rank) * 2);
                SpellVisuals.impact(shot.level, shot.spell.id(), point, direction);
            }
            return false;
        }
    }

    private record Hit(Vec3 point, LivingEntity target, boolean actual) {}

    private static Hit traceLoaded(ServerLevel level, LivingEntity caster, Vec3 start, Vec3 end, double inflate, ClipContext.Block clip) {
        return traceLoaded(level, caster, start, end, inflate, clip, false);
    }

    private static Hit traceLoaded(ServerLevel level, LivingEntity caster, Vec3 start, Vec3 end, double inflate,
                                   ClipContext.Block clip, boolean includeProtected) {
        if (loaded(level, start, end)) return trace(level, caster, start, end, inflate, clip, includeProtected);
        Vec3 present = start;
        Vec3 missing = end;
        for (int i = 0; i < 12; i++) {
            Vec3 mid = present.lerp(missing, .5);
            if (loaded(level, start, mid)) present = mid; else missing = mid;
        }
        return present.equals(start) ? new Hit(start, null, false) : trace(level, caster, start, present, inflate, clip, includeProtected);
    }

    private static Hit trace(ServerLevel level, LivingEntity caster, Vec3 start, Vec3 end, double inflate,
                             ClipContext.Block clip, boolean includeProtected) {
        var block = level.clip(new ClipContext(start, end, clip, ClipContext.Fluid.NONE, caster));
        boolean hitBlock = block.getType() != HitResult.Type.MISS;
        Vec3 boundary = hitBlock ? block.getLocation() : end;
        Vec3 point = boundary;
        double closest = start.distanceToSqr(boundary);
        LivingEntity target = null;
        for (Entity entity : level.getEntitiesOfClass(Entity.class, new AABB(start, boundary).inflate(inflate + EPSILON), Combat::hittable)) {
            LivingEntity candidate = SpellEffects.resolveTarget(entity);
            if (candidate == null || candidate == caster || !includeProtected && !allowed(caster, candidate)) continue;
            AABB actual = entity.getBoundingBox();
            AABB bounds = actual.inflate(inflate);
            Vec3 location = bounds.contains(start) ? start : bounds.clip(start, boundary).orElse(null);
            if (location == null) continue;
            double distance = start.distanceToSqr(location);
            if (distance < closest || distance == closest && !hitBlock && target == null) {
                // An inflated hitbox may extend through a thin solid wall while the entity does not.
                Vec3 surface = new Vec3(Math.clamp(location.x, actual.minX, actual.maxX),
                        Math.clamp(location.y, actual.minY, actual.maxY), Math.clamp(location.z, actual.minZ, actual.maxZ));
                if (!visible(level, caster, location, surface)) continue;
                closest = distance;
                point = location;
                target = candidate;
            }
        }
        return new Hit(point, target, target != null || hitBlock);
    }

    private static boolean hittable(Entity entity) {
        return entity instanceof LivingEntity living && valid(living) && living.isPickable() || SpellEffects.isProxy(entity);
    }

    private static boolean visible(ServerLevel level, LivingEntity caster, Vec3 from, Vec3 to) {
        return loaded(level, from, to) && (from.distanceToSqr(to) < EPSILON
                || level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, caster)).getType() == HitResult.Type.MISS);
    }

    /** Traverse just the horizontal chunk columns along the segment without requesting any chunks. */
    private static boolean loaded(ServerLevel level, Vec3 from, Vec3 to) {
        int x = BlockPos.containing(from).getX() >> 4;
        int z = BlockPos.containing(from).getZ() >> 4;
        int endX = BlockPos.containing(to).getX() >> 4;
        int endZ = BlockPos.containing(to).getZ() >> 4;
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        int sx = Double.compare(dx, 0);
        int sz = Double.compare(dz, 0);
        while (true) {
            if (!level.hasChunk(x, z)) return false;
            if (x == endX && z == endZ) return true;
            double tx = x == endX ? Double.POSITIVE_INFINITY : ((x + (sx > 0 ? 1 : 0)) * 16.0 - from.x) / dx;
            double tz = z == endZ ? Double.POSITIVE_INFINITY : ((z + (sz > 0 ? 1 : 0)) * 16.0 - from.z) / dz;
            if (tx <= tz) x += sx; else z += sz;
        }
    }
}
