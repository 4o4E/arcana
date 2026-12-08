package dev.mcharry.arcana.effect;

import com.mojang.authlib.GameProfile;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.item.ArcanaItems;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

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

    private static ServerPlayer survivalPlayer(GameTestHelper test) {
        var level = test.getLevel();
        UUID id = UUID.randomUUID();
        var profile = new GameProfile(id, "arcana_test_" + id.toString().substring(0, 4));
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
