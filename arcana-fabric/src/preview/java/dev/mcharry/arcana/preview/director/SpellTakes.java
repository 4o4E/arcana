package dev.mcharry.arcana.preview.director;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.PreviewMana;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.preview.capture.PreviewCapture;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Shows representative successful uses of the shipped spells, not synthetic spell effects. */
public final class SpellTakes {
    private static final Set<String> ACTOR = Set.of("obliviate", "legilimens", "homenum_revelio", "fidelius_charm", "occlumency", "protego");
    private static final Set<String> LIVING = Set.of("liberacorpus", "wingardium_leviosa", "aguamenti", "engorgio", "reducio", "avifors", "draconifors", "ducklifors");
    private static final Set<String> COUNTERCAST = Set.of("fidelius_charm", "occlumency", "protego");
    private static final Set<String> TERRAIN = Set.of("aguamenti", "incendio", "confringo", "reducto");
    private final IntegratedServer server;
    private final UUID owner;
    private final MagicStage stage;
    private final List<String> ids;
    private final List<String> failures = new ArrayList<>();
    private final List<Entity> fixtures = new ArrayList<>(); // Server thread.
    private int index, ticks, released = -1, motions;
    private long started = System.nanoTime();
    private volatile long restoreTerrainAt;
    private volatile String id;
    private CompletableFuture<Subject> preparation;
    private CompletableFuture<String> verification;
    private Subject subject;
    private ServerPlayer actor;
    private EmbeddedChannel actorChannel;
    private boolean recording;
    private volatile int applications, primaryTarget, shields;
    private volatile String message = "", actorMessage = "";
    private volatile Vec3 lifted;
    private volatile boolean visualEffect;

    private record Subject(LivingEntity target, float health, ItemEntity item, ArcanaBroom broom,
                           Vec3 initial, BlockPos block) { }

    SpellTakes(IntegratedServer server, UUID owner, MagicStage stage) {
        this.server = server;
        this.owner = owner;
        this.stage = stage;
        var all = new ArrayList<>(SpellCatalog.all().stream().map(SpellCatalog.Spell::id).toList());
        all.add(0, "basic");
        String requested = System.getProperty("arcana.preview.spellIds", "");
        ids = requested.isBlank() ? List.copyOf(all) : List.copyOf(Arrays.asList(requested.split(",")));
        require(new HashSet<>(ids).size() == ids.size() && all.containsAll(ids), "Unknown or duplicate requested spell: " + ids);
    }

    boolean tick(Minecraft client) {
        if (index == ids.size()) return true;
        // Temporary water and fire are reverted by the actual mod before staging the next take.
        if (preparation == null && server.getTickCount() < restoreTerrainAt) return false;
        if (preparation == null) {
            id = ids.get(index);
            started = System.nanoTime();
            preparation = onServer(this::prepare);
            return false;
        }
        require(System.nanoTime() - started < 25_000_000_000L, "Spell take timed out: " + id
                + " prepared=" + preparation.isDone() + " screen=" + client.gui.screen()
                + " active=" + client.isWindowActive() + " held=" + client.player.getMainHandItem());
        if (!preparation.isDone()) return false;
        if (!recording) {
            subject = preparation.join();
            if (!ArcanaClient.worldInput(client) || !ArcanaClient.holdingWand(client)
                    || subject.target != null && client.level.getEntity(subject.target.getId()) == null
                    || subject.item != null && client.level.getEntity(subject.item.getId()) == null
                    || subject.broom != null && client.level.getEntity(subject.broom.getId()) == null) return false;
            if (++ticks < 10) return false;
            ticks = applications = shields = motions = 0;
            primaryTarget = -1;
            released = -1;
            lifted = null;
            visualEffect = false;
            message = actorMessage = "";
            recording = true;
            PreviewCapture.pairedSection(id);
            System.out.println("ARCANA_SPELL_START " + id);
            return false;
        }
        ticks++;
        boolean basic = id.equals("basic");
        if (id.equals("liberacorpus") && released < 0) {
            var entity = client.level.getEntity(subject.target.getId());
            if (entity != null) {
                Vec3 offset = entity.getBoundingBox().getCenter().subtract(client.player.getEyePosition());
                client.player.setXRot((float) -Math.toDegrees(Math.atan2(offset.y, Math.hypot(offset.x, offset.z))));
            }
        }
        if (ticks == 12 || basic && (ticks == 31 || ticks == 50 || ticks == 69)) {
            if (basic) ClientPlayNetworking.send(new ArcanaNet.Basic());
            else ClientPlayNetworking.send(new ArcanaNet.Cast(id));
        }
        if (basic && applications == 4 && released < 0) released = ticks;
        if (released >= 0) {
            int elapsed = ticks - released;
            if (elapsed == 5 && COUNTERCAST.contains(id)) {
                onServer(() -> {
                    PreviewMana.refill(actor);
                    Combat.cast(actor, id.equals("protego") ? "stupefy" : "legilimens");
                    return null;
                });
            }
            if (elapsed == 12 && (id.equals("crucio") || id.equals("wingardium_leviosa"))) {
                right(client, InputConstants.PRESS);
                if (id.equals("wingardium_leviosa")) client.player.turn(0, -55);
            }
            if (id.equals("wingardium_leviosa") && elapsed == 22) client.mouseHandler.onScroll(client.getWindow().handle(), 0, 2);
            if (id.equals("wingardium_leviosa") && elapsed == 33) {
                var entity = client.level.getEntity(subject.target.getId());
                if (entity != null) lifted = entity.position();
                right(client, InputConstants.RELEASE);
            }
            if (id.equals("crucio") && elapsed == 42) right(client, InputConstants.RELEASE);
            if (elapsed >= verificationTick(id) && verification == null) verification = onServer(this::verify);
        }
        if (verification != null && verification.isDone() && ticks >= released + verificationTick(id) + 16) {
            String proof = verification.join();
            if (proof == null) reject("release without expected effect");
            else System.out.println("ARCANA_SPELL_PROOF " + id + "\t" + proof);
            advance(client);
        } else if (released < 0 && ticks > (basic ? 100 : 80)) {
            reject("production release was not observed (motions=" + motions + ")");
            advance(client);
        }
        return false;
    }

    private void advance(Minecraft client) {
        PreviewCapture.pairedSection(null);
        if (client.gui.screen() != null) client.player.closeContainer();
        if (++index == ids.size()) {
            onServer(() -> {
                clearFixtures();
                if (actor != null) {
                    server.getPlayerList().remove(actor);
                    actorChannel.finishAndReleaseAll();
                }
                return null;
            });
        }
        recording = false;
        ticks = 0;
        preparation = null;
        verification = null;
    }

    private static int verificationTick(String id) {
        return switch (id) {
            case "protego", "periculum", "wingardium_leviosa", "expecto_patronum" -> 56;
            case "fidelius_charm", "occlumency", "crucio" -> 44;
            case "diffindo", "accio_broom" -> 32;
            default -> 19;
        };
    }

    private void reject(String why) {
        failures.add(id);
        System.err.println("ARCANA_SPELL_UNCONFIRMED " + id + " " + why + " [motions=" + motions + ", effects=" + applications
                + ", target=" + primaryTarget + ", messages=" + message + " / " + actorMessage + "]");
    }

    String failure() { return failures.isEmpty() ? null : "Unconfirmed spell takes: " + String.join(", ", failures); }

    void motion(String spell, int duration, int combo) {
        if (!spell.equals(id) || !recording) return;
        if (spell.equals("basic")) {
            if (combo >= 0 && combo < 3) ++motions;
        } else if (duration == 8) {
            motions++;
            released = ticks;
        }
    }

    public static void observeApply(LivingEntity caster, String spell, LivingEntity target) {
        var take = PreviewDirector.activeSpellTakes();
        if (take == null || !take.owner.equals(caster.getUUID()) || !spell.equals(take.id)) return;
        take.applications++;
        take.primaryTarget = target == null ? -1 : target.getId();
        if (TERRAIN.contains(spell)) take.restoreTerrainAt = take.server.getTickCount() + 101L;
    }

    public static void observeBasicDamage(LivingEntity caster, LivingEntity target) {
        var take = PreviewDirector.activeSpellTakes();
        if (take != null && "basic".equals(take.id) && take.owner.equals(caster.getUUID())) {
            take.applications++;
            take.primaryTarget = target.getId();
        }
    }

    String currentSpell() { return id; }

    public static void observeParticles(Vec3 pos) {
        var take = PreviewDirector.activeSpellTakes();
        if (take == null) return;
        var offset = pos.subtract(take.stage.playerMark());
        var radial = offset.horizontalDistanceSqr();
        if ("periculum".equals(take.id) && radial < .01 && offset.y > 4
                || "protego_totalum".equals(take.id) && Math.abs(radial - 25) < .1 && Math.abs(offset.y - .2) < .1) {
            take.visualEffect = true;
        }
    }

    public static void observeTell(LivingEntity recipient, String text) {
        var take = PreviewDirector.activeSpellTakes();
        if (take == null) return;
        if (take.owner.equals(recipient.getUUID())) take.message = text;
        if (recipient == take.actor) take.actorMessage = text;
    }

    public static void observeShield(LivingEntity target) {
        var take = PreviewDirector.activeSpellTakes();
        if (take != null && take.owner.equals(target.getUUID())) take.shields++;
    }

    private static void right(Minecraft client, int action) {
        var win = client.getWindow();
        client.mouseHandler.onButton(win.handle(), new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0), action);
    }

    private <T> CompletableFuture<T> onServer(Callable<T> task) {
        var result = new CompletableFuture<T>();
        server.execute(() -> {
            try { result.complete(task.call()); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    private ServerPlayer player() {
        var player = server.getPlayerList().getPlayer(owner);
        require(player != null && !server.isPublished(), "Spell fixtures must stay in a private, unpublished world");
        return player;
    }

    private void clearFixtures() {
        fixtures.forEach(Entity::discard);
        fixtures.clear();
        var level = player().level();
        BlockPos block = stage.origin().offset(0, 1, -2);
        if (level.getBlockState(block).is(Blocks.IRON_DOOR) || level.getBlockState(block).is(Blocks.CHEST)) {
            level.setBlockAndUpdate(block, Blocks.AIR.defaultBlockState());
            if (level.getBlockState(block.above()).is(Blocks.IRON_DOOR)) level.setBlockAndUpdate(block.above(), Blocks.AIR.defaultBlockState());
        }
    }

    private Subject prepare() {
        clearFixtures();
        var player = player();
        var level = player.level();
        var spell = SpellCatalog.get(id);
        player.removeAllEffects();
        player.setRemainingFireTicks(0);
        PreviewMana.refill(player);
        boolean lowAim = id.equals("cistem_aperio") || id.equals("arania_exumai");
        Vec3 start = stage.playerMark();
        float pitch = id.equals("periculum") ? -78 : lowAim ? 13 : 0;
        player.teleportTo(level, start.x, start.y, start.z, Set.of(), 180, pitch, true);
        if (actor != null) actor.setPos(stage.point(-4, 1, 7));
        LivingEntity target = null;
        Vec3 mark = stage.point(.5, 1, -3.5);
        if (ACTOR.contains(id)) {
            target = actor();
            actor.removeAllEffects();
            actor.setHealth(actor.getMaxHealth());
            PreviewMana.refill(actor);
            actor.snapTo(stage.point(.5, 1, -3), 0, 0);
            actor.setDeltaMovement(Vec3.ZERO);
        } else if (spell.delivery() == SpellCatalog.Delivery.BOLT || LIVING.contains(id)) {
            if (id.equals("arania_exumai")) {
                var spider = EntityTypes.SPIDER.create(level, EntitySpawnReason.COMMAND);
                spider.snapTo(stage.point(.5, 1, -1.8), 0, 0);
                spider.removeAllGoals(goal -> true);
                require(level.addFreshEntity(spider), "Spider fixture did not spawn");
                target = spider;
            } else {
                var golem = stage.addHitTarget(player);
                golem.setNoAi(false);
                golem.removeAllGoals(goal -> true);
                target = golem;
            }
            fixtures.add(target);
        }
        ItemStack offhand = ItemStack.EMPTY;
        ItemEntity item = null;
        ArcanaBroom broom = null;
        BlockPos block = stage.origin().offset(0, 1, -2);
        switch (id) {
            case "liberacorpus" -> {
                target.setNoGravity(true);
                target.setPos(mark.add(0, .25, 0));
                target.addEffect(new MobEffectInstance(MobEffects.LEVITATION, 160, 0));
            }
            case "aguamenti" -> target.setRemainingFireTicks(160);
            case "scourgify" -> player.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 180, 0));
            case "reparo" -> {
                offhand = new ItemStack(Items.IRON_SWORD);
                offhand.setDamageValue(100);
            }
            case "specialis_revelio" -> {
                offhand = new ItemStack(Items.IRON_SWORD);
                offhand.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 2);
            }
            case "alohomora" -> {
                level.setBlockAndUpdate(block, Blocks.IRON_DOOR.defaultBlockState());
                level.setBlockAndUpdate(block.above(), Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            }
            case "cistem_aperio" -> level.setBlockAndUpdate(block, Blocks.CHEST.defaultBlockState());
            case "accio" -> {
                Vec3 pos = stage.point(.5, 1.15, -1.5);
                item = new ItemEntity(level, pos.x, pos.y, pos.z, new ItemStack(Items.DIAMOND, 3), 0, 0, 0);
                item.setPickUpDelay(80);
                require(level.addFreshEntity(item), "Accio item did not spawn");
                mark = pos;
                fixtures.add(item);
            }
            case "accio_broom" -> {
                var stack = BuiltInRegistries.ITEM.stream().map(ItemStack::new).filter(ArcanaItems::isBroom).findFirst().orElseThrow();
                var base = stage.origin().offset(0, 0, -3);
                player.setItemSlot(EquipmentSlot.OFFHAND, stack);
                var hit = new BlockHitResult(Vec3.atBottomCenterOf(base.above()), Direction.UP, base, false);
                require(UseBlockCallback.EVENT.invoker().interact(player, level, InteractionHand.OFF_HAND, hit).consumesAction(), "Broom placement failed");
                broom = level.getEntitiesOfClass(ArcanaBroom.class, new AABB(base).inflate(2)).getFirst();
                mark = broom.position();
                fixtures.add(broom);
            }
            case "nox" -> SpellEffects.apply(level, player, "lumos", 1, null, player.getEyePosition());
            default -> { }
        }
        player.setItemSlot(EquipmentSlot.OFFHAND, offhand);
        player.inventoryMenu.broadcastFullState();
        return new Subject(target, target == null ? 0 : target.getHealth(), item, broom, mark, block);
    }

    private ServerPlayer actor() {
        if (actor != null) return actor;
        var profile = new GameProfile(UUID.randomUUID(), "ArcanaTestTarget");
        var cookie = CommonListenerCookie.createInitial(profile, false);
        actor = new ServerPlayer(server, player().level(), profile, cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        // Same packet sink the game's GameTests use. No network listener is opened.
        actorChannel = new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, actor, cookie);
        actor.setGameMode(GameType.SURVIVAL);
        actor.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        Combat.learn(actor, "legilimens");
        Combat.learn(actor, "stupefy");
        return actor;
    }

    private String verify() {
        var player = player();
        var target = subject.target;
        var level = player.level();
        if (applications < 1) return null;
        boolean hit = target != null && primaryTarget == target.getId();
        boolean damage = hit && target.getHealth() < subject.health;
        boolean confirmed = switch (id) {
            case "basic" -> hit && damage && applications == 4 && motions == 3;
            case "avada_kedavra" -> hit && !target.isAlive();
            case "crucio" -> damage && target.hasEffect(MobEffects.WEAKNESS);
            case "imperio" -> hit && SpellEffects.compelled(target);
            case "stupefy" -> hit && target.hasEffect(MobEffects.BLINDNESS) && target.hasEffect(MobEffects.SLOWNESS);
            case "petrificus_totalus" -> hit && SpellEffects.restrained(target);
            case "confringo", "incendio" -> hit && target.isOnFire();
            case "levicorpus" -> hit && target.hasEffect(MobEffects.LEVITATION);
            case "liberacorpus" -> hit && !target.hasEffect(MobEffects.LEVITATION) && target.hasEffect(MobEffects.SLOW_FALLING);
            case "rictusempra" -> hit && target.hasEffect(MobEffects.NAUSEA);
            case "expelliarmus" -> hit && SpellEffects.silenced(target, null);
            case "protego" -> shields == 1;
            case "expecto_patronum" -> player.hasEffect(MobEffects.ABSORPTION);
            case "impedimenta" -> hit && target.hasEffect(MobEffects.SLOWNESS);
            case "fidelius_charm", "occlumency" -> actorMessage.contains("意识受到保护");
            case "alohomora" -> level.getBlockState(subject.block).getValue(DoorBlock.OPEN);
            case "lumos" -> player.hasEffect(MobEffects.NIGHT_VISION);
            case "nox" -> !player.hasEffect(MobEffects.NIGHT_VISION);
            case "accio" -> subject.item.getZ() > subject.initial.z + .45;
            case "accio_broom" -> subject.broom.distanceToSqr(player) < 5;
            case "wingardium_leviosa" -> hit && lifted != null && lifted.y > target.getY() + .15;
            case "reparo" -> player.getOffhandItem().getDamageValue() < 100;
            case "scourgify" -> !player.hasEffect(MobEffects.WEAKNESS);
            case "aguamenti" -> !target.isOnFire();
            case "legilimens" -> hit && message.contains("已习得技能");
            case "obliviate" -> hit && Combat.mana(actor) < Combat.maxMana(actor) && SpellEffects.silenced(actor, "legilimens");
            case "homenum_revelio" -> message.contains("ArcanaTestTarget");
            case "specialis_revelio" -> message.contains("sharpness 2");
            case "engorgio" -> hit && target.getScale() > 1.4;
            case "reducio" -> hit && target.getScale() < .7;
            case "diminuendo" -> player.getScale() < .8;
            case "avifors", "draconifors", "ducklifors" -> hit && hasProxy(target.position());
            case "animagus" -> player.hasEffect(MobEffects.SPEED) && hasProxy(player.position());
            case "cistem_aperio" -> player.containerMenu != player.inventoryMenu;
            case "protego_totalum", "periculum" -> visualEffect;
            default -> damage;
        };
        return confirmed ? "release=" + applications + " target=" + primaryTarget + " healthBefore=" + subject.health
                + " healthAfter=" + (target == null ? 0 : target.getHealth()) + " " + message + " " + actorMessage : null;
    }

    private boolean hasProxy(Vec3 at) {
        return !player().level().getEntitiesOfClass(Mob.class, new AABB(at, at).inflate(2), SpellEffects::isProxy).isEmpty();
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
