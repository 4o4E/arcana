package dev.mcharry.arcana.decor.material.sapling;

import com.mojang.serialization.JsonOps;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.FlowerPotBlock;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPots;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class HubMaterialSaplingGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);
    // The stock 8x8x8 empty chamber is too short even with an open roof. Work above
    // its walls, reserve horizontal padding for the canopy, and clear each trial.
    private static final BlockPos TREE_POS = new BlockPos(4, 11, 4);
    private static final List<BlockPos> SQUARE = List.of(BlockPos.ZERO, new BlockPos(1, 0, 0),
        new BlockPos(0, 0, 1), new BlockPos(1, 0, 1));
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    @GameTest
    public void privateFeaturesKeepEveryNativeFieldExceptTrunkAndLeaves(GameTestHelper test) {
        checkFeature(test, TreeFeatures.BIRCH, HubMaterialSaplings.BIRCH, "birch");
        checkFeature(test, TreeFeatures.BIRCH_BEES_005, HubMaterialSaplings.BIRCH_BEES, "birch");
        checkFeature(test, TreeFeatures.SPRUCE, HubMaterialSaplings.SPRUCE, "spruce");
        checkFeature(test, TreeFeatures.MEGA_SPRUCE, HubMaterialSaplings.MEGA_SPRUCE, "spruce");
        checkFeature(test, TreeFeatures.MEGA_PINE, HubMaterialSaplings.MEGA_PINE, "spruce");
        test.succeed();
    }

    private static void checkFeature(GameTestHelper test, ResourceKey<Feature> stock, ResourceKey<Feature> variant, String species) {
        var registries = test.getLevel().registryAccess();
        var features = registries.lookupOrThrow(Registries.FEATURE);
        var vanilla = (TreeFeature) features.getOrThrow(stock).value();
        var arcana = (TreeFeature) features.getOrThrow(variant).value();
        var random = RandomSource.create(39);
        test.assertValueEqual(arcana.trunkProvider().value().getState(null, random, BlockPos.ZERO),
            block(species + "_log").defaultBlockState(), "Exact Arcana trunk state for " + variant.identifier());
        test.assertValueEqual(arcana.foliageProvider().value().getState(null, random, BlockPos.ZERO),
            block(species + "_leaves").defaultBlockState(), "Exact Arcana foliage state for " + variant.identifier());
        var withStockProviders = new TreeFeature(vanilla.trunkProvider(), arcana.trunkPlacer(), vanilla.foliageProvider(),
            arcana.foliagePlacer(), arcana.rootPlacer(), arcana.minimumSize(), arcana.decorators(), arcana.ignoreVines(),
            arcana.belowTrunkProvider());
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        test.assertValueEqual(Feature.DIRECT_CODEC.encodeStart(ops, withStockProviders).getOrThrow(),
            Feature.DIRECT_CODEC.encodeStart(ops, vanilla).getOrThrow(), "Unchanged native feature fields for " + variant.identifier());
    }

    @GameTest(skyAccess = true, padding = 16)
    public void singleBirchFlowerBranchAndSingleSpruceGrowNativeTrees(GameTestHelper test) {
        var level = test.getLevel();
        var origin = test.absolutePos(TREE_POS);
        assertClearPlot(test, origin);
        for (String name : List.of("birch", "spruce")) {
            var sapling = (SaplingBlock) block(name + "_sapling");
            for (boolean withFlower : List.of(false, true)) {
                try {
                    level.setBlockAndUpdate(origin.below(), block("dirt").defaultBlockState());
                    if (withFlower) {
                        var flower = block("poppy").defaultBlockState();
                        test.assertTrue(flower.is(BlockTags.FLOWERS), "Arcana flower is visible to native TreeGrower");
                        var near = origin.offset(2, 0, 2);
                        level.setBlockAndUpdate(near.below(), Blocks.DIRT.defaultBlockState());
                        level.setBlockAndUpdate(near, flower);
                    }
                    var stage0 = sapling.defaultBlockState();
                    test.assertTrue(stage0.canSurvive(level, origin), "Native sapling accepts Arcana substrate");
                    level.setBlockAndUpdate(origin, stage0);
                    test.assertTrue(sapling.isValidBonemealTarget(level, origin, stage0, BonemealSource.INTERACTION), "Native bone-meal target");
                    var random = new LegacyRandomSource(313) {
                        @Override public float nextFloat() { return 0.0F; } // Deterministically permits the bee decorator.
                    };
                    grow(level, origin, random);
                    test.assertValueEqual(level.getBlockState(origin), stage0.setValue(SaplingBlock.STAGE, 1), "Native stage advance preserves ID");
                    grow(level, origin, random);
                    test.assertTrue(level.getBlockState(origin).is(block(name + "_log")), "Single sapling produced its Arcana trunk");
                    test.assertTrue(plotHas(level, origin, block(name + "_leaves")), "Single sapling produced its Arcana foliage");
                    test.assertValueEqual(plotHas(level, origin, Blocks.BEE_NEST), name.equals("birch") && withFlower,
                        "Only the birch flower branch runs the native bee decorator");
                } finally {
                    clearPlot(level, origin);
                }
            }
        }
        test.succeed();
    }

    @GameTest(skyAccess = true, padding = 16)
    public void bothMixedSpruceMegaChoicesMatchNativeShapeAndRandomStream(GameTestHelper test) {
        var origin = test.absolutePos(TREE_POS);
        assertClearPlot(test, origin);
        var arcana = block("spruce_sapling");
        var vanilla = Blocks.SPRUCE_SAPLING;
        TreeShape first = null;
        for (int pick = 0; pick < 2; pick++) {
            var baseline = growMega(test, origin, List.of(vanilla, vanilla, vanilla, vanilla), 3, pick, true);
            var withVanillaTrigger = growMega(test, origin, List.of(arcana, vanilla, arcana, vanilla), 3, pick, false);
            var withArcanaTrigger = growMega(test, origin, List.of(arcana, vanilla, arcana, vanilla), 0, pick, false);
            test.assertValueEqual(withVanillaTrigger, baseline, "Mixed vanilla trigger keeps native selected shape and random stream");
            test.assertValueEqual(withArcanaTrigger, baseline, "Mixed Arcana trigger keeps native selected shape and random stream");
            if (pick == 0) {
                first = baseline;
                test.assertValueEqual(growMega(test, origin, List.of(arcana, arcana, arcana, arcana), 3, pick, false),
                    baseline, "Pure Arcana spruce keeps native shape and RNG");
            } else {
                test.assertFalse(baseline.leaves().equals(first.leaves()), "Native mega spruce and mega pine have different crowns");
            }
        }
        test.succeed();
    }

    @GameTest(skyAccess = true, padding = 16)
    public void failedSpruceMegaRestoresAllExactStatesAndRejectsOtherSpecies(GameTestHelper test) {
        var level = test.getLevel();
        var origin = test.absolutePos(TREE_POS);
        assertClearPlot(test, origin);
        var a = block("spruce_sapling");
        var v = Blocks.SPRUCE_SAPLING;
        for (int trigger : List.of(0, 3)) {
            try {
                var initial = square(level, origin, List.of(a, v, a, v));
                level.setBlockAndUpdate(origin.above(), Blocks.STONE.defaultBlockState());
                grow(level, origin.offset(SQUARE.get(trigger)), new MegaChoice(0));
                for (int i = 0; i < 4; i++) {
                    test.assertValueEqual(level.getBlockState(origin.offset(SQUARE.get(i))), initial.get(i),
                        "Blocked 2x2 restores exact block ID and stage at corner " + i);
                }
                test.assertTrue(level.getBlockState(origin.above()).is(Blocks.STONE), "The obstruction is retained");
            } finally {
                clearPlot(level, origin);
            }
        }
        try {
            var initial = square(level, origin, List.of(a, v, a, Blocks.BIRCH_SAPLING));
            grow(level, origin, new MegaChoice(1));
            test.assertTrue(level.getBlockState(origin).is(block("spruce_log")), "Wrong species leaves the native single-tree fallback");
            for (int i = 1; i < 4; i++) {
                test.assertValueEqual(level.getBlockState(origin.offset(SQUARE.get(i))), initial.get(i),
                    "Incomplete same-species footprint does not consume other seedlings");
            }
        } finally {
            clearPlot(level, origin);
        }
        test.succeed();
    }

    @GameTest
    public void saplingItemsAndVanillaShellPotInteractions(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos, Blocks.FLOWER_POT.defaultBlockState());
        test.assertValueEqual(HubMaterialSaplings.sources().size(), 5, "Exact two saplings and three filled pots");
        test.assertValueEqual(HubMaterialSaplings.items().size(), 2, "Only unpotted saplings have independent items");
        for (var entry : HubMaterialSaplings.sources().entrySet()) {
            var target = BuiltInRegistries.BLOCK.getOptional(entry.getKey()).orElseThrow();
            test.assertTrue(target != entry.getValue() && target.getClass() == entry.getValue().getClass(), "Exact independent native class");
            if (target instanceof SaplingBlock) {
                test.assertTrue(target.defaultBlockState().is(BlockTags.SAPLINGS) && new ItemStack(target).is(ItemTags.SAPLINGS), "Native sapling tags");
                test.assertTrue(target.defaultBlockState().isRandomlyTicking(), "Native random ticks retained");
                for (var state : target.getStateDefinition().getPossibleStates()) {
                    var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
                    test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), state, "Exact stage and ID persistence");
                    assertDrops(test, pos, state, Set.of(target.asItem()));
                }
                continue;
            }
            var vanillaPot = (FlowerPotBlock) entry.getValue();
            var arcanaPot = (FlowerPotBlock) target;
            test.assertValueEqual(arcanaPot.asItem(), Items.AIR, "Itemless filled pot");
            test.assertFalse(arcanaPot.defaultBlockState().hasBlockEntity(), "No filled-pot block entity");
            test.assertTrue(arcanaPot.defaultBlockState().is(BlockTags.FLOWER_POTS), "Native filled-pot tag");
            test.assertTrue(arcanaPot.getPotted() == block(BuiltInRegistries.BLOCK.getKey(vanillaPot.getPotted()).getPath()),
                "Arcana pot holds the registered Arcana seedling");
            for (var pot : List.of(vanillaPot, arcanaPot)) {
                var shell = pot == vanillaPot ? Blocks.FLOWER_POT : HubMaterialPots.item().getBlock();
                level.setBlockAndUpdate(pos, shell.defaultBlockState());
                var item = pot.getPotted().asItem();
                var held = new ItemStack(item);
                var result = level.getBlockState(pos).useItemOn(held, level, player, InteractionHand.MAIN_HAND, hit);
                test.assertTrue(result.consumesAction() && held.isEmpty(), "Native insertion consumes the seedling");
                var state = level.getBlockState(pos);
                test.assertValueEqual(state, pot.defaultBlockState(), "Native pot lookup preserves the content family");
                test.assertTrue(state.getCloneItemStack(level, pos, false).is(item), "Pick block returns the exact seedling");
                assertDrops(test, pos, state, Set.of(shell.asItem(), item));
                test.assertFalse(BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, pos), "A filled pot cannot grow a tree");
                player.getInventory().clearContent();
                test.assertTrue(state.useWithoutItem(level, player, hit).consumesAction(), "Native unpot interaction");
                test.assertTrue(level.getBlockState(pos).is(shell), "Unpot restores the same shell");
                test.assertTrue(player.getInventory().contains(new ItemStack(item)), "Unpot returns the exact seedling");
            }
        }
        test.succeed();
    }

    private static void assertDrops(GameTestHelper test, BlockPos pos, BlockState state, Set<net.minecraft.world.item.Item> items) {
        var drops = Block.getDrops(state, test.getLevel(), pos, null);
        test.assertValueEqual(drops.stream().map(ItemStack::getItem).collect(Collectors.toSet()), items, "Native loot identities");
        test.assertTrue(drops.size() == items.size() && drops.stream().allMatch(stack -> stack.getCount() == 1), "Native loot counts");
    }

    private static TreeShape growMega(GameTestHelper test, BlockPos origin, List<Block> corners, int trigger, int pick, boolean vanilla) {
        var level = test.getLevel();
        try {
            square(level, origin, corners);
            var random = new MegaChoice(pick);
            grow(level, origin.offset(SQUARE.get(trigger)), random);
            var log = vanilla ? Blocks.SPRUCE_LOG : block("spruce_log");
            var leaf = vanilla ? Blocks.SPRUCE_LEAVES : block("spruce_leaves");
            for (var corner : SQUARE) {
                test.assertTrue(level.getBlockState(origin.offset(corner)).is(log), "Native mega tree consumes all four seedlings");
            }
            Set<BlockPos> logs = new HashSet<>();
            Set<BlockPos> leaves = new HashSet<>();
            Set<BlockPos> podzol = new HashSet<>();
            for (var pos : plot(origin)) {
                var state = level.getBlockState(pos);
                if (state.is(log)) logs.add(pos.subtract(origin));
                if (state.is(leaf)) leaves.add(pos.subtract(origin));
                if (state.is(Blocks.PODZOL)) podzol.add(pos.subtract(origin));
            }
            test.assertTrue(!leaves.isEmpty() && !podzol.isEmpty(), "Mega grows native foliage and native podzol");
            return new TreeShape(logs, leaves, podzol, random.nextLong());
        } finally {
            clearPlot(level, origin);
        }
    }

    private static List<BlockState> square(ServerLevel level, BlockPos origin, List<Block> corners) {
        for (var pos : BlockPos.betweenClosed(origin.offset(-4, -1, -4), origin.offset(5, -1, 5))) {
            level.setBlock(pos, block("dirt").defaultBlockState(), QUIET);
        }
        var states = List.of(corners.get(0).defaultBlockState().setValue(SaplingBlock.STAGE, 1), corners.get(1).defaultBlockState(),
            corners.get(2).defaultBlockState(), corners.get(3).defaultBlockState().setValue(SaplingBlock.STAGE, 1));
        for (int i = 0; i < 4; i++) level.setBlockAndUpdate(origin.offset(SQUARE.get(i)), states.get(i));
        return states;
    }

    private static void grow(ServerLevel level, BlockPos pos, RandomSource random) {
        var state = level.getBlockState(pos);
        ((SaplingBlock) state.getBlock()).performBonemeal(level, random, pos, state, BonemealSource.INTERACTION);
    }

    private static Iterable<BlockPos> plot(BlockPos origin) {
        return BlockPos.betweenClosed(origin.offset(-7, -1, -7), origin.offset(8, 33, 8));
    }

    private static boolean plotHas(ServerLevel level, BlockPos origin, Block block) {
        for (var pos : plot(origin)) if (level.getBlockState(pos).is(block)) return true;
        return false;
    }

    private static void assertClearPlot(GameTestHelper test, BlockPos origin) {
        var level = test.getLevel();
        for (var pos : plot(origin)) {
            if (!level.getBlockState(pos).isAir()) {
                test.assertTrue(false, "The reserved sky plot is occupied before growth at " + pos);
            }
        }
    }

    private static void clearPlot(ServerLevel level, BlockPos origin) {
        for (var pos : plot(origin)) {
            if (!level.getBlockState(pos).isAir()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), QUIET);
        }
    }

    private static Block block(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + name)).orElseThrow();
    }

    private record TreeShape(Set<BlockPos> logs, Set<BlockPos> leaves, Set<BlockPos> podzol, long nextRandom) {}

    private static final class MegaChoice extends LegacyRandomSource {
        private final int pick;
        private boolean first = true;

        private MegaChoice(int pick) {
            super(9123);
            this.pick = pick;
        }

        @Override public int nextInt(int bound) {
            int roll = super.nextInt(bound);
            if (!first) return roll;
            first = false;
            if (bound != 2) throw new AssertionError("Expected the first native draw to select one of two spruce mega keys");
            return pick;
        }
    }
}
