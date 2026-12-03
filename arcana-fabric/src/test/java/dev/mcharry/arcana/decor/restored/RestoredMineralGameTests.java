package dev.mcharry.arcana.decor.restored;

import static dev.mcharry.arcana.decor.restored.RestoredBlockAssertions.SAMPLE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWER;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class RestoredMineralGameTests {
    private static final List<String> STORAGE = List.of("gold_block", "coal_block", "iron_block", "diamond_block", "emerald_block", "redstone_block");
    private static final List<Ore> ORES = List.of(new Ore("coal_ore", Items.COAL, 1, 1, 0, 2),
            new Ore("iron_ore", Items.RAW_IRON, 1, 1, 0, 0), new Ore("gold_ore", Items.RAW_GOLD, 1, 1, 0, 0),
            new Ore("diamond_ore", Items.DIAMOND, 1, 1, 3, 7), new Ore("emerald_ore", Items.EMERALD, 1, 1, 3, 7),
            new Ore("lapis_ore", Items.LAPIS_LAZULI, 4, 9, 2, 5), new Ore("nether_quartz_ore", Items.QUARTZ, 1, 1, 2, 5));
    private static final List<Item> TOOLS = List.of(Items.WOODEN_PICKAXE, Items.GOLDEN_PICKAXE, Items.STONE_PICKAXE,
            Items.COPPER_PICKAXE, Items.IRON_PICKAXE, Items.DIAMOND_PICKAXE, Items.NETHERITE_PICKAXE, Items.DIAMOND_AXE);

    @GameTest
    public void mineralStatesMiningTiersAndBeaconTagsMatchVanilla(GameTestHelper test) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        int count = 0;
        for (var path : mineralPaths()) {
            var pair = RestoredBlockAssertions.pair(test, path);
            RestoredBlockAssertions.sameTags(test, pair, RestoredBlockAssertions.MOTION_TAGS);
            RestoredBlockAssertions.sameTags(test, pair, List.of(BlockTags.MINEABLE_WITH_PICKAXE, BlockTags.NEEDS_STONE_TOOL,
                    BlockTags.NEEDS_IRON_TOOL, BlockTags.NEEDS_DIAMOND_TOOL, BlockTags.INCORRECT_FOR_WOODEN_TOOL,
                    BlockTags.INCORRECT_FOR_GOLD_TOOL, BlockTags.INCORRECT_FOR_STONE_TOOL, BlockTags.INCORRECT_FOR_COPPER_TOOL,
                    BlockTags.INCORRECT_FOR_IRON_TOOL, BlockTags.INCORRECT_FOR_DIAMOND_TOOL, BlockTags.INCORRECT_FOR_NETHERITE_TOOL,
                    BlockTags.BEACON_BASE_BLOCKS));
            var vanilla = pair.vanilla().defaultBlockState();
            var restored = pair.restored().defaultBlockState();
            for (var item : Stream.concat(Stream.of(ItemStack.EMPTY), TOOLS.stream().map(ItemStack::new)).toList()) {
                player.setItemInHand(InteractionHand.MAIN_HAND, item);
                String label = path + " with " + item;
                test.assertValueEqual(item.isCorrectToolForDrops(restored), item.isCorrectToolForDrops(vanilla), label + " correct tier");
                test.assertValueEqual(item.getDestroySpeed(restored), item.getDestroySpeed(vanilla), label + " tool speed");
                test.assertValueEqual(restored.getDestroyProgress(player, level, pos), vanilla.getDestroyProgress(player, level, pos), label + " mining progress");
            }
            count += RestoredBlockAssertions.compareStates(test, pair, 1);
        }
        test.assertValueEqual(count, 13, "Vanilla-to-Arcana mineral and redstone state pairs");
        test.succeed();
    }

    @GameTest
    public void loadedLootTablesMatchForNormalFortuneAndSilkTouch(GameTestHelper test) {
        var pick = new ItemStack(Items.NETHERITE_PICKAXE);
        var silk = enchantedPick(test, Enchantments.SILK_TOUCH, 1);
        var fortune = enchantedPick(test, Enchantments.FORTUNE, 3);
        for (var ore : ORES) {
            var pair = RestoredBlockAssertions.pair(test, ore.path);
            boolean bonusObserved = false;
            for (long seed = 1; seed <= 64; seed++) {
                var normal = compareLoot(test, pair, pick, seed, "normal");
                var bonus = compareLoot(test, pair, fortune, seed, "Fortune III");
                assertOreDrops(test, ore, normal, 1, ore.path + " normal table");
                assertOreDrops(test, ore, bonus, 4, ore.path + " Fortune table");
                bonusObserved |= bonus.get(ore.resource) > normal.get(ore.resource);
            }
            test.assertTrue(bonusObserved, ore.path + " Fortune actually increases drops for some fixed seeds");
            test.assertValueEqual(compareLoot(test, pair, silk, 1, "Silk Touch"), Map.of(pair.restored().asItem(), 1), ore.path + " Silk Touch self-drop");
        }
        for (var path : Stream.concat(STORAGE.stream(), RestoredTrapdoorGameTests.PATHS.stream()).toList()) {
            var pair = RestoredBlockAssertions.pair(test, path);
            for (var tool : List.of(pick, fortune, silk)) {
                test.assertValueEqual(compareLoot(test, pair, tool, 1, tool.toString()), Map.of(pair.restored().asItem(), 1), path + " always drops its own item");
            }
        }
        test.succeed();
    }

    @GameTest
    public void survivalHarvestSpawnsCorrectItemsAndExperience(GameTestHelper test) {
        var player = (ServerPlayer) test.makeMockServerPlayer(GameType.SURVIVAL);
        var pick = new ItemStack(Items.NETHERITE_PICKAXE);
        var silk = enchantedPick(test, Enchantments.SILK_TOUCH, 1);
        var fortune = enchantedPick(test, Enchantments.FORTUNE, 3);
        for (var ore : ORES) {
            var pair = RestoredBlockAssertions.pair(test, ore.path);
            for (var block : List.of(pair.vanilla(), pair.restored())) {
                var xpObserved = new HashSet<Integer>();
                // Exercise random XP from the real harvest path without reseeding the shared world RNG.
                for (int attempt = 0; attempt < (ore.minimumXp == ore.maximumXp ? 1 : 32); attempt++) {
                    var normal = harvest(test, player, block, pick);
                    assertOreDrops(test, ore, normal.drops, 1, block + " normal harvest");
                    assertExperience(test, ore, normal, block + " normal harvest");
                    xpObserved.add(normal.xp);
                }
                test.assertTrue(ore.minimumXp == ore.maximumXp || xpObserved.size() > 1, block + " variable XP should not be constant");
                var bonus = harvest(test, player, block, fortune);
                assertOreDrops(test, ore, bonus.drops, 4, block + " Fortune harvest");
                assertExperience(test, ore, bonus, block + " Fortune harvest");
                test.assertValueEqual(harvest(test, player, block, silk), new Harvest(Map.of(block.asItem(), 1), 0), block + " Silk Touch harvest");
                test.assertValueEqual(harvest(test, player, block, ItemStack.EMPTY), new Harvest(Map.of(), 0), block + " wrong-tool harvest");
            }
        }
        for (var path : STORAGE) {
            var pair = RestoredBlockAssertions.pair(test, path);
            for (var block : List.of(pair.vanilla(), pair.restored())) {
                test.assertValueEqual(harvest(test, player, block, pick), new Harvest(Map.of(block.asItem(), 1), 0), block + " correct-tool harvest");
                test.assertValueEqual(harvest(test, player, block, ItemStack.EMPTY), new Harvest(Map.of(), 0), block + " wrong-tool harvest");
            }
        }
        test.succeed();
    }

    @GameTest
    public void redstoneBlockWeakPowerDrivesWireAndTrapdoor(GameTestHelper test) {
        var source = RestoredBlockAssertions.pair(test, "redstone_block");
        var door = RestoredBlockAssertions.pair(test, "iron_trapdoor").restored();
        var wirePos = SAMPLE;
        var sourcePos = wirePos.west();
        var doorPos = wirePos.east();
        var level = test.getLevel();
        var absoluteSource = test.absolutePos(sourcePos);
        test.setBlock(wirePos.below(), Blocks.STONE);
        test.setBlock(wirePos, Blocks.REDSTONE_WIRE);
        test.setBlock(doorPos, door);
        assertCircuit(test, wirePos, doorPos, false);
        for (var block : List.of(source.vanilla(), source.restored())) {
            test.setBlock(sourcePos, block);
            var state = level.getBlockState(absoluteSource);
            test.assertTrue(state.isSignalSource(), block + " advertises redstone output");
            for (var direction : Direction.values()) {
                test.assertValueEqual(state.getSignal(level, absoluteSource, direction), 15, block + " weak power " + direction);
                test.assertValueEqual(state.getDirectSignal(level, absoluteSource, direction), 0, block + " direct power " + direction);
            }
            assertCircuit(test, wirePos, doorPos, true);
            test.setBlock(sourcePos, Blocks.AIR);
            assertCircuit(test, wirePos, doorPos, false);
        }
        org.slf4j.LoggerFactory.getLogger(RestoredMineralGameTests.class).info("ARCANA_RESTORED_REDSTONE_PROOF_OK");
        test.succeed();
    }

    private record Ore(String path, Item resource, int minimumItems, int maximumItems, int minimumXp, int maximumXp) {}
    private record Harvest(Map<Item, Integer> drops, int xp) {}

    private static List<String> mineralPaths() {
        return Stream.concat(STORAGE.stream(), ORES.stream().map(Ore::path)).toList();
    }

    private static ItemStack enchantedPick(GameTestHelper test, ResourceKey<Enchantment> enchantment, int rank) {
        var stack = new ItemStack(Items.NETHERITE_PICKAXE);
        stack.enchant(test.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(enchantment), rank);
        return stack;
    }

    private static Map<Item, Integer> compareLoot(GameTestHelper test, RestoredBlockAssertions.Pair pair, ItemStack tool, long seed, String label) {
        test.assertTrue(pair.restored().asItem() instanceof BlockItem item && item.getBlock() == pair.restored(), pair.path() + " owns its drop item");
        var vanilla = rollLoot(test, pair.vanilla(), tool, seed);
        var restored = rollLoot(test, pair.restored(), tool, seed);
        // Only the vanilla source block's own item may change namespace; all normal ore resources must match exactly.
        Integer count = vanilla.remove(pair.vanilla().asItem());
        if (count != null) vanilla.merge(pair.restored().asItem(), count, Integer::sum);
        test.assertValueEqual(restored, vanilla, pair.path() + " " + label + " loot at seed " + seed);
        return restored;
    }

    private static Map<Item, Integer> rollLoot(GameTestHelper test, Block block, ItemStack tool, long seed) {
        var level = test.getLevel();
        var tableId = block.getLootTable().orElseThrow();
        var table = level.getServer().reloadableRegistries().getLootTable(tableId);
        test.assertTrue(table != LootTable.EMPTY, "Missing loaded loot table: " + tableId);
        var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                .withParameter(LootContextParams.BLOCK_STATE, block.defaultBlockState())
                .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(test.absolutePos(SAMPLE)))
                .withParameter(LootContextParams.TOOL, tool).create(LootContextParamSets.BLOCK);
        var drops = new HashMap<Item, Integer>();
        for (var stack : table.getRandomItems(params, RandomSource.create(seed))) addStack(drops, stack);
        return drops;
    }

    private static Harvest harvest(GameTestHelper test, ServerPlayer player, Block block, ItemStack tool) {
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        var vicinity = new AABB(pos).inflate(1);
        test.setBlock(SAMPLE, block);
        player.setItemInHand(InteractionHand.MAIN_HAND, tool.copy());
        test.assertTrue(player.gameMode.destroyBlock(pos), block + " was mined by a survival player");
        test.assertBlockPresent(Blocks.AIR, SAMPLE);
        var items = level.getEntitiesOfClass(ItemEntity.class, vicinity);
        var orbs = level.getEntitiesOfClass(ExperienceOrb.class, vicinity);
        var drops = new HashMap<Item, Integer>();
        for (var entity : items) addStack(drops, entity.getItem());
        int xp = 0;
        for (var orb : orbs) {
            // Same-denomination XP can combine during award; getValue() alone only counts one orb in the stack.
            var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            orb.saveWithoutId(output);
            xp += orb.getValue() * output.buildResult().getIntOr("Count", 1);
        }
        items.forEach(Entity::discard);
        orbs.forEach(Entity::discard);
        return new Harvest(drops, xp);
    }

    private static void addStack(Map<Item, Integer> drops, ItemStack stack) {
        drops.merge(stack.getItem(), stack.getCount(), Integer::sum);
    }

    private static void assertOreDrops(GameTestHelper test, Ore ore, Map<Item, Integer> drops, int multiplier, String label) {
        test.assertValueEqual(drops.keySet(), java.util.Set.of(ore.resource), label + " resource type");
        int count = drops.getOrDefault(ore.resource, 0);
        test.assertTrue(count >= ore.minimumItems && count <= ore.maximumItems * multiplier, label + " item count: " + count);
    }

    private static void assertExperience(GameTestHelper test, Ore ore, Harvest harvest, String label) {
        test.assertTrue(harvest.xp >= ore.minimumXp && harvest.xp <= ore.maximumXp, label + " XP out of range: " + harvest.xp);
    }

    private static void assertCircuit(GameTestHelper test, net.minecraft.core.BlockPos wire, net.minecraft.core.BlockPos door, boolean on) {
        test.assertBlockProperty(wire, POWER, on ? 15 : 0);
        test.assertBlockProperty(door, OPEN, on);
        test.assertBlockProperty(door, POWERED, on);
    }
}
