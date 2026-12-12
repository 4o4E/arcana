package dev.mcharry.arcana.effect;

import com.mojang.authlib.GameProfile;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.entity.Dementor;
import dev.mcharry.arcana.entity.Patronus;
import dev.mcharry.arcana.entity.PatronusForm;
import dev.mcharry.arcana.entity.PatronusShield;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.net.PossessionNet.Control;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.RandomSource;

public final class EffectGameTests {
    @GameTest
    public void allFortyFourDispatch(GameTestHelper test) {
        test.assertValueEqual(44, SpellCatalog.all().size(), "Paper learnable spell count");
        var caster = test.spawnWithNoFreeWill(EntityTypes.VILLAGER, 1, 1, 1);
        for (var spell : SpellCatalog.all()) {
            var target = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 1, 2);
            cast(caster, spell.id(), target);
            target.discard();
        }
        test.succeed();
    }

    @GameTest
    public void shieldDamageAndStatus(GameTestHelper test) {
        var caster = test.spawnWithNoFreeWill(EntityTypes.VILLAGER, 1, 1, 1);
        var target = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 1, 2);
        cast(target, "protego", target);
        var world = test.getLevel();
        test.assertFalse(SpellEffects.blocked(world, target, caster, "avifors"), net.minecraft.network.chat.Component.literal("Aimed utility does not burn the shield"));
        test.assertTrue(SpellEffects.blocked(world, target, caster, "basic"), "Shield catches the first bolt");
        test.assertTrue(!SpellEffects.blocked(world, target, caster, "basic"), "Shield is consumed");
        cast(target, "protego_totalum", target);
        float health = target.getHealth();
        SpellEffects.damage(world, caster, target, 10);
        test.assertTrue(Math.abs((health - target.getHealth()) - 6) < .1, "Zone reduces spell damage by 40 percent");
        cast(caster, "stupefy", target);
        test.assertTrue(target.hasEffect(MobEffects.BLINDNESS) && target.hasEffect(MobEffects.SLOWNESS), "Hurt immunity does not erase timed status");
        test.succeed();
    }

    @GameTest(maxTicks = 130)
    public void restoreScaleAndStone(GameTestHelper test) {
        var caster = test.spawnWithNoFreeWill(EntityTypes.VILLAGER, 1, 1, 1);
        var target = test.spawn(EntityTypes.IRON_GOLEM, 2, 1, 2);
        target.setNoGravity(true);
        double scale = target.getAttributeValue(Attributes.SCALE);
        cast(caster, "engorgio", target);
        test.assertTrue(target.getAttributeValue(Attributes.SCALE) > scale, "Target scales up");
        cast(caster, "petrificus_totalus", target);
        test.assertTrue(SpellEffects.silenced(target, "basic") && target.isNoAi(), "Stone disables movement, AI and casting");
        test.assertValueEqual(Petrification.progress(target), 1, "The render transition begins at the feet");
        var aliases = test.getLevel().getEntitiesOfClass(Interaction.class, target.getBoundingBox().inflate(1),
                proxy -> SpellEffects.resolveTarget(proxy) == target);
        test.assertValueEqual(1, aliases.size(), "Stone proxy is hittable as the true target");
        test.runAtTickTime(26, () -> test.assertValueEqual(Petrification.progress(target),
            Petrification.ANIMATION_TICKS + 1, "The full model becomes stone during the hold"));
        test.runAtTickTime(95, () -> {
            test.assertValueEqual(scale, target.getAttributeValue(Attributes.SCALE), "Scale returns to base");
            test.assertTrue(!SpellEffects.silenced(target, "basic") && !target.isNoAi(), "Stone expiry restores former AI and casting");
            test.assertTrue(aliases.getFirst().isRemoved(), "Proxy is removed on expiry");
            test.assertValueEqual(Petrification.progress(target), 0, "The render transition clears on expiry");
            test.succeed();
        });
    }

    @GameTest
    public void realStoneCureAndMountedPossessionAreExclusive(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var target = test.spawn(EntityTypes.IRON_GOLEM, 2, 1, 2);
        var boat = test.spawn(net.minecraft.world.entity.EntityTypes.OAK_BOAT, 2, 1, 2);
        try {
            test.assertTrue(!SpellEffects.curePetrification(target), "A remedy cannot be spent on a healthy target");
            cast(caster, "petrificus_totalus", target);
            test.assertTrue(SpellEffects.curePetrification(target) && !target.isNoAi() && !SpellEffects.restrained(target),
                    "A real petrification is removed and the prior AI restored");
            test.assertTrue(target.startRiding(boat, true, false), "The target is aboard the test vehicle");
            test.assertTrue(!SpellEffects.state(test.getLevel()).bodies.possessions.begin(caster, target), "Cannot seize a mounted target");
            target.stopRiding();
            test.assertTrue(SpellEffects.state(test.getLevel()).bodies.possessions.begin(caster, target), "The dismounted target can be possessed");
        } finally {
            test.getLevel().getServer().getPlayerList().remove(caster);
        }
        test.succeed();
    }

    @GameTest
    public void imperioBlocksRidesInBothDirectionsEvenWhenForced(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var body = survivalPlayer(test);
        var rider = test.spawnWithNoFreeWill(EntityTypes.CHICKEN, 1, 1, 1);
        var boat = test.spawn(EntityTypes.OAK_BOAT, 2, 1, 2);
        var broom = test.spawn(dev.mcharry.arcana.entity.ArcanaBroom.TYPE, 2, 1, 2);
        var seat = test.spawn(dev.mcharry.arcana.entity.DecorationInteraction.TYPE, 2, 1, 2);
        var sessions = SpellEffects.state(test.getLevel()).bodies.possessions;
        try {
            test.assertTrue(sessions.begin(caster, body), "Possession starts on foot");
            for (var player : List.of(caster, body)) {
                for (var vehicle : List.of(boat, broom, seat)) {
                    test.assertTrue(!player.startRiding(vehicle, true, false) && !vehicle.isVehicle(),
                            "Even a forced ride cannot move a possession participant");
                }
                test.assertTrue(!rider.startRiding(player, true, false) && !player.isVehicle(),
                        "A possession participant cannot acquire a passenger either");
            }
            sessions.clear(body);
            test.assertTrue(body.startRiding(boat, true, false), "Riding returns after release");
            body.stopRiding();
        } finally {
            sessions.clear(caster);
            test.getLevel().getServer().getPlayerList().remove(body);
            test.getLevel().getServer().getPlayerList().remove(caster);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 65)
    public void imperioConflictsDoNotSpendManaOrStartCooldown(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var target = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 1, 3);
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 1, 1))));
        caster.setYRot(0);
        caster.setXRot(0);
        caster.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        Combat.learn(caster, "imperio");
        double before = Combat.mana(caster);
        var sessions = SpellEffects.state(test.getLevel()).bodies.possessions;
        var boss = test.spawnWithNoFreeWill(EntityTypes.WARDEN, 1, 1, 1);
        test.assertTrue("boss".equals(sessions.conflict(caster, boss)) && !sessions.begin(caster, boss), "Boss exclusion");
        boss.discard();
        cast(caster, "petrificus_totalus", target);
        Combat.cast(caster, "imperio");
        test.runAtTickTime(24, () -> {
            test.assertTrue(Combat.mana(caster) == before && sessions.control(caster) == null,
                    "A clearly petrified target costs nothing");
            test.assertTrue(SpellEffects.curePetrification(target), "Petrification is still active");
            cast(target, "protego", target);
            Combat.cast(caster, "imperio");
        });
        test.runAtTickTime(51, () -> {
            test.assertTrue(Combat.mana(caster) == before - SpellCatalog.get("imperio").mana()
                    && sessions.control(caster) == null && !SpellEffects.blocked(test.getLevel(), target, caster, "imperio"),
                    "A legal retry can fire immediately, consumes the shield and costs exactly one cast");
            test.getLevel().getServer().getPlayerList().remove(caster);
            test.succeed();
        });
    }

    @GameTest(maxTicks = 40)
    public void imperioCancelsNavigationAndThrottlesUse(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var body = test.spawn(dev.mcharry.arcana.beast.trail.TrailBeasts.CRUP, 2, 1, 2);
        var destination = test.absolutePos(new BlockPos(3, 1, 3));
        var node = new net.minecraft.world.level.pathfinder.Node(destination.getX(), destination.getY(), destination.getZ());
        var path = new net.minecraft.world.level.pathfinder.Path(new ArrayList<>(List.of(node)), destination, true);
        test.assertTrue(body.getNavigation().moveTo(path, 1), "The mob starts with a live path");
        var sessions = SpellEffects.state(test.getLevel()).bodies.possessions;
        test.assertTrue(sessions.begin(caster, body) && body.getNavigation().isDone(), "Possession clears the old route");
        var session = sessions.control(caster);
        test.runAtTickTime(23, () -> {
            sessions.input(caster, new Control(session.id, Control.USE, Float.NaN, 0));
            sessions.input(caster, new Control(session.id, Control.USE | 4096, 0, 0));
            test.assertTrue(session.actions == 0, "Invalid aim or flags cannot trigger species actions");
            for (int i = 0; i < 12; i++) sessions.input(caster, new Control(session.id, Control.USE, i, 0));
            test.assertTrue(session.yaw == 3, "Only a bounded burst updates the body in one tick");
        });
        test.runAtTickTime(25, () -> {
            test.assertTrue(session.nextUse > test.getLevel().getGameTime(), "Species use has a server cooldown");
            long next = session.nextUse;
            sessions.input(caster, new Control(session.id, Control.USE, 0, 0));
            test.runAtTickTime(26, () -> {
                test.assertTrue(session.nextUse == next, "Repeated use during cooldown is ignored");
                for (int i = 0; i < 8; i++) sessions.input(caster, new Control(session.id, Control.FORWARD, 0, 0));
                sessions.input(caster, new Control(session.id, Control.EXIT, 0, 0));
                test.assertTrue(!body.isNoAi() && body.getNavigation().isDone() && sessions.control(caster) == null,
                        "An exit bypasses input throttling and does not replay the old path");
                test.getLevel().getServer().getPlayerList().remove(caster);
                test.succeed();
            });
        });
    }

    @GameTest(maxTicks = 90)
    public void imperioControlsMobUntilReleased(GameTestHelper test) {
        var caster = survivalPlayer(test);
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 1, 1))));
        var target = test.spawn(EntityTypes.IRON_GOLEM, 2, 1, 2);
        double initialMana = Combat.mana(caster);
        var possession = SpellEffects.state(test.getLevel()).bodies.possessions;
        cast(caster, "imperio", target);
        var session = possession.control(caster);
        test.assertTrue(session != null && SpellEffects.actionsLocked(caster) && SpellEffects.actionsLocked(target),
                "Both ordinary controls lock after the spell hits");
        test.assertTrue(target.isNoAi() && SoulAppearance.phase(target) == 1, "The hit starts the soul effect and suppresses AI");
        target.setTarget(caster);
        test.assertTrue(target.getTarget() == null, "External retargeting cannot restore mob aggression");
        var anchor = caster.position();
        var before = target.position();
        test.runAtTickTime(23, () -> {
            test.assertTrue(session.ready && SoulAppearance.phase(target) == SoulAppearance.CONTROLLED, "The soul returns into the target");
            SpellEffects.possessionInput(caster, new Control(session.id + 1, Control.EXIT, 0, 0));
            test.assertTrue(possession.control(caster) == session, "A stale session cannot exit a later possession");
            SpellEffects.possessionInput(caster, new Control(session.id, Control.FORWARD, 0, 0));
        });
        test.runAtTickTime(26, () -> {
            test.assertTrue(target.getZ() > before.z + .2 && Combat.mana(caster) < initialMana,
                    "Authorized input moves the target while mana drains");
        });
        test.runAtTickTime(73, () -> {
            test.assertTrue(possession.control(caster) == session, "There is no fixed spell timeout");
            test.assertTrue(caster.position().equals(anchor) && initialMana - Combat.mana(caster) >= 18,
                    "The body remains anchored and the caster spends five mana per second even without input");
            test.assertTrue(target.getZ() < before.z + 1.7, "Stale input stops movement without ending the session");
            SpellEffects.possessionInput(caster, new Control(session.id, Control.EXIT, 0, 0));
            test.assertTrue(!SpellEffects.actionsLocked(caster) && !SpellEffects.actionsLocked(target)
                    && !target.isNoAi() && SoulAppearance.phase(target) == 0, "Voluntary exit restores both bodies and mob AI");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 45)
    public void imperioPlayerControlGetsReleasedAtZeroMana(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var target = survivalPlayer(test);
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 1, 1))));
        target.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 1, 1))));
        var possession = SpellEffects.state(test.getLevel()).bodies.possessions;
        cast(caster, "imperio", target);
        var session = possession.control(caster);
        test.assertTrue(session != null && SpellEffects.actionsLocked(target), "A survival player can be possessed");
        var slot = new net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket(3);
        target.connection.handleSetCarriedItem(slot);
        test.assertTrue(target.getInventory().getSelectedSlot() != 3, "Target cannot change the selected item");
        Combat.drainMana(caster, Combat.mana(caster) - 7.4);
        var before = target.position();
        test.runAtTickTime(24, () -> {
            SpellEffects.possessionInput(target, new Control(session.id, Control.EXIT, 0, 0));
            test.assertTrue(possession.control(caster) == session, "The victim cannot send controller input");
            SpellEffects.possessionInput(caster, new Control(session.id, Control.FORWARD, 0, 0));
        });
        test.runAtTickTime(28, () -> {
            test.assertTrue(target.getZ() > before.z + .2, "The actual target player is moved server side");
            var line = net.minecraft.network.chat.PlayerChatMessage.unsigned(caster.getUUID(), "Arcana possession fixture");
            test.assertTrue(!possession.chat(caster, line) && !possession.chat(target, line),
                    "The caster uses possession chat and the target cannot chat while controlled");
        });
        test.runAtTickTime(31, () -> {
            test.assertTrue(possession.control(caster) == null && Combat.mana(caster) == 0
                    && !SpellEffects.actionsLocked(target) && SoulAppearance.phase(target) == 0,
                    "Mana exhaustion ends possession and unlocks the target");
            target.connection.handleSetCarriedItem(slot);
            test.assertTrue(target.getInventory().getSelectedSlot() == 3, "Regular input resumes after release");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 46)
    public void imperioRoutesAttackAndUse(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var body = survivalPlayer(test);
        var victim = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 1, 3);
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 1, 1))));
        body.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 1, 1))));
        cast(caster, "imperio", body);
        var session = SpellEffects.state(test.getLevel()).bodies.possessions.control(caster);
        var health = victim.getHealth();
        test.runAtTickTime(23, () -> {
            body.attack(victim);
            test.assertTrue(health == victim.getHealth(), "Target cannot attack independently");
            SpellEffects.possessionInput(caster, new Control(session.id, Control.ATTACK, 0, 0));
        });
        test.runAtTickTime(26, () -> {
            test.assertTrue(victim.getHealth() < health, "Controller attacks from the possessed player's position");
            body.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SHIELD));
            SpellEffects.possessionInput(caster, new Control(session.id, Control.USE | Control.HOLD_USE, 90, -30));
        });
        test.runAtTickTime(29, () -> {
            test.assertTrue(body.isUsingItem() && body.getYRot() == 90 && body.getXRot() == -30, "Use follows controller aim");
            SpellEffects.possessionInput(caster, new Control(session.id, 0, 90, -30));
        });
        test.runAtTickTime(33, () -> {
            test.assertTrue(!body.isUsingItem(), "Releasing use ends a held action");
            SpellEffects.possessionInput(caster, new Control(session.id, Control.EXIT, 90, -30));
            test.assertTrue(!SpellEffects.actionsLocked(body), "Voluntary exit releases the player");
            test.succeed();
        });
    }

    @GameTest
    public void imperioPreservesPriorNoAiAndHandlesUnload(GameTestHelper test) {
        var caster = survivalPlayer(test);
        var target = test.spawnWithNoFreeWill(EntityTypes.CHICKEN, 2, 1, 2);
        target.setNoAi(true);
        target.setHealth(1);
        var possessions = SpellEffects.state(test.getLevel()).bodies.possessions;
        cast(caster, "imperio", target);
        test.assertTrue(target.isAlive() && possessions.control(caster) != null, "Possession does not kill fragile targets");
        SpellEffects.possessionInput(caster, new Control(possessions.control(caster).id, Control.EXIT, 0, 0));
        test.assertTrue(target.isNoAi() && SoulAppearance.phase(target) == 0, "Pre-existing NoAI is retained on early exit");
        cast(caster, "imperio", target);
        target.discard();
        test.runAtTickTime(3, () -> {
            test.assertTrue(possessions.control(caster) == null && !SpellEffects.actionsLocked(caster), "Target unload frees its caster");
            test.succeed();
        });
    }

    @GameTest
    public void stoneShattersUnderReducto(GameTestHelper test) {
        var caster = test.spawnWithNoFreeWill(EntityTypes.VILLAGER, 1, 1, 1);
        var target = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 1, 2);
        var small = test.spawnWithNoFreeWill(EntityTypes.SILVERFISH, 2, 1, 3);
        var smallDebris = new StoneDebris(small.getBbWidth(), small.getBbHeight());
        var largeDebris = new StoneDebris(target.getBbWidth(), target.getBbHeight());
        test.assertTrue(smallDebris.count() < largeDebris.count() && smallDebris.speed() < largeDebris.speed()
            && smallDebris.fragmentSize() < largeDebris.fragmentSize(), "Larger statues scatter more and larger pieces farther");
        cast(caster, "petrificus_totalus", target);
        cast(caster, "reducto", target);
        test.assertTrue(!target.isAlive(), "Reducto shatters the stone through hurt immunity");
        test.assertTrue(!SpellEffects.silenced(target, "basic"), "Shattering immediately removes the stone");
        var items = test.getLevel().getEntitiesOfClass(ItemEntity.class, target.getBoundingBox().inflate(2),
            item -> item.getItem().is(Items.COBBLESTONE) || SpellEffects.isProxy(item));
        test.assertTrue(items.isEmpty(), "Stone shards are visual particles and never enter the item or proxy tables");
        test.succeed();
    }

    @GameTest(maxTicks = 130)
    public void terrainRestoresWithoutFluidSpread(GameTestHelper test) {
        var player = survivalPlayer(test);
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 2, 1))));
        BlockPos dirt = new BlockPos(4, 1, 2);
        BlockPos source = new BlockPos(1, 2, 3);
        BlockPos support = source.below();
        test.setBlock(dirt, Blocks.COARSE_DIRT);
        test.setBlock(support, Blocks.STONE);
        Vec3 blast = Vec3.atCenterOf(test.absolutePos(dirt));
        Vec3 water = Vec3.atCenterOf(test.absolutePos(source));
        var level = test.getLevel();
        SpellEffects.apply(level, player, "reducto", 1, null, blast);
        SpellEffects.apply(level, player, "aguamenti", 1, null, water);
        test.assertBlockPresent(Blocks.AIR, dirt);
        test.assertBlockPresent(Blocks.WATER, source);
        List<BlockPos> neighbors = List.of(source.east(), source.west(), source.south(), source.north());
        test.runAtTickTime(25, () -> neighbors.forEach(pos -> test.assertBlockNotPresent(Blocks.WATER, pos)));
        test.runAtTickTime(110, () -> {
            test.assertBlockPresent(Blocks.COARSE_DIRT, dirt);
            test.assertBlockPresent(Blocks.AIR, source);
            test.succeed();
        });
    }

    @GameTest(maxTicks = 90)
    public void forgetLocksOnlyLearnedIds(GameTestHelper test) {
        var player = survivalPlayer(test);
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 2))));
        player.setNoGravity(true);
        var caster = test.spawnWithNoFreeWill(EntityTypes.VILLAGER, 1, 2, 1);
        double mana = Combat.mana(player);
        test.assertTrue(Combat.learn(player, "stupefy") && Combat.learn(player, "reparo"), "Test player has two learned spells");
        cast(caster, "obliviate", player);
        test.assertTrue(SpellEffects.silenced(player, "stupefy") && SpellEffects.silenced(player, "reparo"), "Obliviate locks learned spell IDs");
        test.assertTrue(!SpellEffects.silenced(player, "basic"), "Obliviate does not silence basic attack");
        test.assertTrue(Math.abs(mana - Combat.mana(player) - Combat.maxMana(player) * .12) < .001, "Obliviate drains 12% maximum mana at rank 1");
        test.runAtTickTime(80, () -> {
            test.assertTrue(!SpellEffects.silenced(player, "stupefy") && !SpellEffects.silenced(player, "reparo"), "Learned spells unlock after expiry");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 35)
    public void liftScrollAndRelease(GameTestHelper test) {
        var player = survivalPlayer(test);
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 1, 1))));
        player.setYRot(0);
        player.setXRot(0);
        player.setNoGravity(true);
        player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        double initialMana = Combat.mana(player);
        var origin = player.getEyePosition().add(0, -.12, 3);
        var item = new ItemEntity(test.getLevel(), origin.x, origin.y, origin.z, new ItemStack(Items.STICK), 0, 0, 0);
        item.setNoGravity(true);
        test.getLevel().addFreshEntity(item);
        SpellEffects.apply(test.getLevel(), player, "wingardium_leviosa", 1, null, player.getEyePosition().add(0, 0, 7));
        SpellEffects.focus(player, 0);
        SpellEffects.focus(player, 2);
        test.runAtTickTime(8, () -> {
            test.assertTrue(item.position().z > origin.z + .2, "Scroll pushes hovering item further from the eye");
            test.assertTrue(Combat.mana(player) < initialMana, "Held lift spends mana pulses");
            SpellEffects.focus(player, 1);
            test.assertTrue(Math.abs(item.getDeltaMovement().z) < 1e-6, "Release clears horizontal motion");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 60)
    public void fourthBasicWaitsForItsRelease(GameTestHelper test) {
        verifyFourthBasic(test, false);
    }

    @GameTest(maxTicks = 60)
    public void swappingTheWandCancelsFourthBasic(GameTestHelper test) {
        verifyFourthBasic(test, true);
    }

    @GameTest(maxTicks = 105)
    public void corporealPatronusChannelsAndTimesOut(GameTestHelper test) {
        var level = test.getLevel();
        var player = survivalPlayer(test);
        Vec3 start = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 1)));
        player.snapTo(start, 0, 0);
        player.setNoGravity(true);
        player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        var source = level.getServer().createCommandSourceStack().withEntity(player);
        var commands = level.getServer().getCommands();
        commands.performPrefixedCommand(source, "arcana unlock expecto_patronum @s 3");
        commands.performPrefixedCommand(source, "arcana patronus set stag");
        test.assertValueEqual(PatronusForm.STAG, Combat.patronus(player), "The command selects the bound form");
        Combat.cast(player, "expecto_patronum");
        test.runAtTickTime(28, () -> {
            Patronus spirit = findPatronus(test, player);
            test.assertValueEqual(PatronusForm.STAG, spirit.form(), "The real cast uses the bound form");
            test.assertFalse(spirit.channeling(), net.minecraft.network.chat.Component.literal("Ordinary release leaves the spirit idle"));
            Combat.focus(player, 0);
        });
        for (int tick : new int[]{33, 38, 43, 48, 55, 60, 65}) {
            test.runAtTickTime(tick, () -> Combat.focus(player, ArcanaNet.Focus.HEARTBEAT));
        }
        test.runAtTickTime(42, () -> test.assertTrue(findPatronus(test, player).channeling(), "Held Use engages the ward"));
        test.runAtTickTime(49, () -> {
            Combat.focus(player, 1);
            test.assertFalse(findPatronus(test, player).channeling(), net.minecraft.network.chat.Component.literal("Release ends channeling immediately"));
        });
        test.runAtTickTime(52, () -> Combat.focus(player, 0));
        test.runAtTickTime(67, () -> test.assertTrue(findPatronus(test, player).channeling(), "A fresh press can channel again"));
        test.runAtTickTime(87, () -> {
            test.assertFalse(findPatronus(test, player).channeling(), net.minecraft.network.chat.Component.literal("A missing heartbeat expires"));
            SpellEffects.dismissPatronus(player);
            test.assertTrue(level.getEntitiesOfClass(Patronus.class, player.getBoundingBox().inflate(7)).isEmpty(), "Dismissal removes the entity");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 70)
    public void sparksRepelTheDementorWithoutSummoningABody(GameTestHelper test) {
        var level = test.getLevel();
        var player = survivalPlayer(test);
        var start = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 1)));
        player.snapTo(start, 0, 0);
        player.setNoGravity(true);
        player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        var floor = new BlockPos(2, 1, 4);
        test.setBlock(floor, Blocks.STONE);
        player.setItemInHand(InteractionHand.OFF_HAND, Dementor.SPAWN_EGG.getDefaultInstance());
        BlockPos block = test.absolutePos(floor);
        var hit = new BlockHitResult(Vec3.atCenterOf(block).add(0, .5, 0), Direction.UP, block, false);
        var use = new UseOnContext(player, InteractionHand.OFF_HAND, hit);
        test.assertTrue(use.getItemInHand().useOn(use).consumesAction(), "The Dementor egg uses the vanilla spawn path");
        var dementors = level.getEntitiesOfClass(Dementor.class, player.getBoundingBox().inflate(5));
        test.assertValueEqual(1, dementors.size(), "The egg spawns a real Dementor");
        var dementor = dementors.getFirst();
        test.runAtTickTime(24, () -> {
            test.assertTrue(DementorAura.pressure(player) > 0 && !player.hasEffect(MobEffects.DARKNESS),
                    "A hunting Dementor creates custom dread without the vanilla effect");
            test.assertTrue(Combat.mana(player) < Combat.maxMana(player), "The aura drains mana");
            test.assertTrue(dementor.getTarget() == player, "The Dementor hunts the player");
            SpellEffects.apply(level, player, "expecto_patronum", 1, player, start);
            test.assertTrue(dementor.getTarget() == null, "The opening wave breaks the hunt");
            test.assertTrue(level.getEntitiesOfClass(Patronus.class, player.getBoundingBox().inflate(6)).isEmpty(), "Sparks have no corporeal form");
        });
        test.runAtTickTime(44, () -> {
            test.assertTrue(dementor.getTarget() == null && dementor.distanceToSqr(start) > 4, "The frightened Dementor flees");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 124)
    public void growingShieldSweepsTwentyDementorsAndTheyDissipate(GameTestHelper test) {
        var level = test.getLevel();
        var player = survivalPlayer(test);
        Vec3 start = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 1)));
        player.snapTo(start, 0, 0);
        player.setNoGravity(true);
        Vec3 center = start.add(0, .7, 0);
        var group = new ArrayList<Dementor>();
        for (int i = 0; i < 20; i++) {
            var target = test.spawn(Dementor.TYPE, new Vec3(1.4 + (i % 5) * .4, 2 + i / 5 * .18, 3.15 + i / 5 * .32));
            target.setNoAi(true);
            group.add(target);
        }
        var behind = test.spawnWithNoFreeWill(Dementor.TYPE, 2, 2, 0);
        var overhead = test.spawn(Dementor.TYPE, new Vec3(2.5, 4.1, 1.5));
        overhead.setNoAi(true);
        var below = test.spawn(Dementor.TYPE, new Vec3(2.5, -.7, 2.8));
        below.setNoAi(true);
        var shield = PatronusShield.emit(level, player, center, 20, true);
        test.assertTrue(shield != null && shield.range() == 50 && shield.phoenix(), "Rank twenty has a fifty-block Phoenix shell");
        test.assertValueEqual(25, PatronusShield.rangeForRank(15), "The first shield rank starts at 25 blocks");
        test.assertTrue(shield.radius(0) < shield.radius(12) && shield.radius(39) == 50, "Radius grows to the configured limit");
        var random = RandomSource.create(22);
        int rolls = 0;
        for (int i = 0; i < 2000; i++) if (PatronusShield.roll(15, random)) rolls++;
        test.assertTrue(rolls > 900 && rolls < 1100 && !PatronusShield.roll(14, random), "The shield roll is half chance and starts at rank 15");
        test.runAtTickTime(12, () -> {
            test.assertTrue(group.stream().allMatch(Dementor::isBanished), "Every exposed enemy touched by the dome is banished");
            test.assertTrue(behind.isBanished() && overhead.isBanished(), "The upper dome covers the rear and the sky above its center");
            test.assertTrue(below.isAlive() && !below.isBanished(), "The dome does not extend below its base plane");
        });
        test.runAtTickTime(116, () -> {
            test.assertTrue(group.stream().allMatch(Dementor::isRemoved), "Banished Dementors dissipate even if their escape is blocked");
            test.succeed();
        });
    }

    private static Patronus findPatronus(GameTestHelper test, ServerPlayer player) {
        var spirits = test.getLevel().getEntitiesOfClass(Patronus.class, player.getBoundingBox().inflate(7));
        test.assertValueEqual(1, spirits.size(), "There is exactly one corporeal Patronus");
        return spirits.getFirst();
    }

    @GameTest(maxTicks = 48)
    public void aWardRepelsSeveralDementorsAndRespectsCover(GameTestHelper test) {
        var level = test.getLevel();
        var player = survivalPlayer(test);
        Vec3 center = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 2)));
        player.snapTo(center, 0, 0);
        player.setNoGravity(true);
        player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        test.setBlock(new BlockPos(3, 2, 2), Blocks.STONE);
        test.setBlock(new BlockPos(3, 3, 2), Blocks.STONE);
        var left = test.spawnWithNoFreeWill(Dementor.TYPE, 1, 2, 4);
        var right = test.spawnWithNoFreeWill(Dementor.TYPE, 3, 2, 4);
        var behind = test.spawnWithNoFreeWill(Dementor.TYPE, 2, 2, 0);
        var covered = test.spawnWithNoFreeWill(Dementor.TYPE, 4, 2, 2);
        SpellEffects.apply(level, player, "expecto_patronum", 3, player, center);
        test.assertTrue(left.isRepelled() && right.isRepelled(), "One forward wave repels both exposed Dementors");
        test.assertTrue(!behind.isRepelled() && !covered.isRepelled(), "The opening arc respects facing and solid cover");
        Combat.focus(player, 0);
        test.runAtTickTime(5, () -> Combat.focus(player, ArcanaNet.Focus.HEARTBEAT));
        test.runAtTickTime(10, () -> Combat.focus(player, ArcanaNet.Focus.HEARTBEAT));
        test.runAtTickTime(15, () -> {
            test.assertTrue(behind.isRepelled(), "Held guidance protects all directions at this rank");
            test.assertTrue(!covered.isRepelled(), "Held guidance still respects solid cover");
            SpellEffects.dismissPatronus(player);
            test.succeed();
        });
    }

    private static void verifyFourthBasic(GameTestHelper test, boolean swapWand) {
        var player = survivalPlayer(test);
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 2, 1))));
        player.setYRot(0);
        player.setXRot(0);
        player.setNoGravity(true);
        player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        var target = test.spawnWithNoFreeWill(EntityTypes.IRON_GOLEM, 2, 2, 4);
        target.setNoGravity(true);
        float initial = target.getHealth();
        for (long tick : new long[] {2, 14, 26}) test.runAtTickTime(tick, () -> Combat.basic(player));

        float[] afterThree = {initial};
        test.runAtTickTime(38, () -> {
            afterThree[0] = target.getHealth();
            test.assertTrue(afterThree[0] < initial, "Earlier basic attacks already reached the golem");
            Combat.basic(player);
        });
        if (swapWand) {
            test.runAtTickTime(40, () -> player.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY));
            test.runAtTickTime(42, () -> player.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand()));
        }
        test.runAtTickTime(43, () -> test.assertValueEqual(afterThree[0], target.getHealth(),
                "No fourth basic damage during the windup"));
        test.runAtTickTime(53, () -> {
            if (swapWand) {
                test.assertValueEqual(afterThree[0], target.getHealth(), "The canceled fourth shot did not reappear when another wand was equipped");
            } else {
                test.assertTrue(target.getHealth() < afterThree[0], "A real fourth projectile hit after the shared release point");
            }
            test.succeed();
        });
    }

    // Several fixtures share the player list and commands resolve profile names across tests.
    private static final java.util.concurrent.atomic.AtomicInteger PLAYER_SEQUENCE = new java.util.concurrent.atomic.AtomicInteger();

    private static ServerPlayer survivalPlayer(GameTestHelper test) {
        var level = test.getLevel();
        UUID id = UUID.randomUUID();
        var profile = new GameProfile(id, "arcana" + PLAYER_SEQUENCE.incrementAndGet());
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(level.getServer(), level, profile, cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static void cast(LivingEntity caster, String id, LivingEntity target) {
        SpellEffects.apply((net.minecraft.server.level.ServerLevel) caster.level(), caster, id, 1, target, target.position());
    }
}
