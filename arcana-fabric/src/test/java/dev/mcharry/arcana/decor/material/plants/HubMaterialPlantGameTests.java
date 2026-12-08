package dev.mcharry.arcana.decor.material.plants;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class HubMaterialPlantGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);
    private static final int NO_SHAPE_UPDATES = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    @GameTest
    public void nativePlantPlacementStateLootAndBonemeal(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        test.assertValueEqual(HubMaterialPlants.sources().size(), 16, "Four flowering plants and twelve filled pots only");
        test.assertValueEqual(HubMaterialPlants.items().size(), 4, "Only the unpotted plants have independent items");
        for (var entry : HubMaterialPlants.sources().entrySet()) {
            Block source = entry.getValue();
            Block target = BuiltInRegistries.BLOCK.getOptional(entry.getKey()).orElseThrow();
            test.assertTrue(source != target && source.getClass() == target.getClass(), entry.getKey() + " native class");
            for (BlockState state : source.getStateDefinition().getPossibleStates()) {
                BlockState registered = target.withPropertiesOf(state);
                var nbt = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, registered).getOrThrow();
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, nbt).getOrThrow(), registered, "Registered state round trip");
                test.assertValueEqual(source.withPropertiesOf(registered), state, "Same native property state");
            }
        }
        level.setBlockAndUpdate(pos.below(), Blocks.DIRT.defaultBlockState());
        FlowerBlock tulip = (FlowerBlock) variant("orange_tulip");
        test.assertValueEqual(tulip.getSuspiciousEffects(), ((FlowerBlock) Blocks.ORANGE_TULIP).getSuspiciousEffects(), "Native stew effect");
        place(test, player, pos.below(), tulip);
        test.assertValueEqual(level.getBlockState(pos), tulip.defaultBlockState(), "Orange tulip native placement");
        assertOwnDrop(test, pos, tulip.defaultBlockState());
        var meal = new ItemStack(Items.BONE_MEAL);
        test.assertFalse(BoneMealItem.growCrop(meal, level, pos), "Orange tulip is not a bone-meal target");
        test.assertValueEqual(meal.getCount(), 1, "No bone meal consumed by tulip");
        level.removeBlock(pos, false);

        for (String name : List.of("lilac", "peony", "rose_bush")) {
            Block flower = variant(name);
            test.assertTrue(flower.asItem() instanceof DoubleHighBlockItem, "Native double-height item for " + name);
            place(test, player, pos.below(), flower);
            BlockState lower = flower.defaultBlockState();
            BlockState upper = upper(flower);
            test.assertValueEqual(level.getBlockState(pos), lower, name + " places lower");
            test.assertValueEqual(level.getBlockState(pos.above()), upper, name + " places upper");
            assertOwnDrop(test, pos, lower);
            test.assertTrue(Block.getDrops(upper, level, pos.above(), null).isEmpty(), name + " upper has no direct loot");
            fertilize(test, pos);
            fertilize(test, pos.above());
            test.assertItemEntityCountIs(flower.asItem(), POS, 2, 2);
            level.removeBlock(pos, false);
            test.assertTrue(level.getBlockState(pos.above()).isAir(), name + " upper drops out when the root is removed");
        }
        test.succeed();
    }

    @GameTest
    public void mixedRosePairPreservesNativeSurvivalBreakAndBonemeal(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        var rose = variant("rose_bush");
        // Audit witness at (-278, 177/178, -599): changed lower, unchanged upper.
        var lower = rose.defaultBlockState();
        var upper = upper(Blocks.ROSE_BUSH);
        level.setBlockAndUpdate(pos.below(), Blocks.DIRT.defaultBlockState());
        level.setBlock(pos, lower, NO_SHAPE_UPDATES);
        level.setBlockAndUpdate(pos.above(), upper);
        test.assertValueEqual(level.getBlockState(pos), lower, "Mixed vanilla upper does not invalidate Arcana lower on neighbor update");
        test.assertTrue(upper.canSurvive(level, pos.above()), "Vanilla upper accepts Arcana lower");
        test.assertValueEqual(upper.updateShape(level, level, pos.above(), Direction.DOWN, pos, lower, level.getRandom()), upper,
            "Vanilla upper accepts Arcana lower on shape update");
        var wrongLower = variant("lilac").defaultBlockState();
        test.assertTrue(upper.updateShape(level, level, pos.above(), Direction.DOWN, pos, wrongLower, level.getRandom()).isAir(),
            "An Arcana lower of a different species does not pair with rose");
        test.assertTrue(upper.updateShape(level, level, pos.above(), Direction.DOWN, pos, upper(rose), level.getRandom()).isAir(),
            "Two uppers still cannot pair");
        fertilize(test, pos);
        fertilize(test, pos.above());
        test.assertItemEntityCountIs(rose.asItem(), POS, 2, 2);
        test.assertItemEntityNotPresent(Items.ROSE_BUSH, POS, 2);

        var creative = test.makeMockPlayer(GameType.CREATIVE);
        GameType.CREATIVE.updatePlayerAbilities(creative.getAbilities());
        test.assertTrue(creative.preventsBlockDrops(), "The mock has native creative block-drop behavior");
        Blocks.ROSE_BUSH.playerWillDestroy(level, pos.above(), upper, creative);
        test.assertTrue(level.getBlockState(pos).isAir(), "Native creative break suppresses loot from the mixed lower");
        test.assertItemEntityCountIs(rose.asItem(), POS, 2, 2);
        level.removeBlock(pos.above(), false);

        level.setBlock(pos, lower, NO_SHAPE_UPDATES);
        level.setBlockAndUpdate(pos.above(), upper);
        var player = (ServerPlayer) test.makeMockServerPlayer(GameType.SURVIVAL);
        test.assertTrue(player.gameMode() == GameType.SURVIVAL && !player.preventsBlockDrops(),
            "The mock has native survival block-drop behavior");
        var control = POS.offset(4, 0, 0);
        var controlPos = test.absolutePos(control);
        level.setBlockAndUpdate(controlPos.below(), Blocks.DIRT.defaultBlockState());
        level.setBlock(controlPos, Blocks.ROSE_BUSH.defaultBlockState(), NO_SHAPE_UPDATES);
        level.setBlockAndUpdate(controlPos.above(), upper);
        test.assertTrue(player.gameMode.destroyBlock(controlPos.above()), "Survival breaks the upper in the vanilla control");
        test.assertTrue(level.getBlockState(controlPos).isAir(), "Vanilla control loses its lower half");
        test.assertItemEntityCountIs(Items.ROSE_BUSH, control, 1, 1);
        test.assertTrue(player.gameMode.destroyBlock(pos.above()), "Survival breaks the vanilla upper of the mixed rose");
        test.assertTrue(level.getBlockState(pos).isAir(), "Survival upper break removes the mixed lower");
        test.assertItemEntityCountIs(rose.asItem(), POS, 2, 3);
        test.assertItemEntityNotPresent(Items.ROSE_BUSH, POS, 2);
        test.succeed();
    }

    @GameTest
    public void filledPotsKeepTheirShellAndNativeContentInteractions(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var hit = hit(pos);
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos, Blocks.FLOWER_POT.defaultBlockState());
        int tested = 0;
        for (var entry : HubMaterialPlants.sources().entrySet()) {
            if (!(entry.getValue() instanceof FlowerPotBlock vanillaPot)) continue;
            var pot = (FlowerPotBlock) BuiltInRegistries.BLOCK.getOptional(entry.getKey()).orElseThrow();
            test.assertValueEqual(pot.asItem(), Items.AIR, "Filled pot has no BlockItem");
            test.assertFalse(pot.defaultBlockState().hasBlockEntity(), "Filled pot has no block entity");
            test.assertTrue(pot.getPotted() != vanillaPot.getPotted(), "The Arcana content key is separate from vanilla");
            for (var family : List.of(vanillaPot, pot)) {
                var shell = family == vanillaPot ? Blocks.FLOWER_POT : HubMaterialPots.item().getBlock();
                level.setBlockAndUpdate(pos, shell.defaultBlockState());
                var content = family.getPotted().asItem();
                var stack = new ItemStack(content);
                var placed = level.getBlockState(pos).useItemOn(stack, level, player, InteractionHand.MAIN_HAND, hit);
                test.assertTrue(placed.consumesAction() && stack.isEmpty(), "Native potting consumes one plant");
                var state = level.getBlockState(pos);
                test.assertValueEqual(state, family.defaultBlockState(), "Vanilla and Arcana plant keys select their own filled pot");
                test.assertTrue(state.getCloneItemStack(level, pos, false).is(content), "Pick block gives the exact plant");
                var drops = Block.getDrops(state, level, pos, null);
                test.assertValueEqual(drops.size(), 2, "Native filled pot drops two stacks");
                test.assertValueEqual(drops.stream().map(ItemStack::getItem).collect(Collectors.toSet()),
                    Set.of(shell.asItem(), content), "Filled pot drops its shell and the exact plant");
                test.assertTrue(drops.stream().allMatch(drop -> drop.getCount() == 1), "Each filled-pot drop has count one");
                test.assertFalse(BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, pos), "Filled pot is not a growth target");
                player.getInventory().clearContent();
                test.assertTrue(state.useWithoutItem(level, player, hit).consumesAction(), "Native unpot interaction succeeds");
                test.assertValueEqual(level.getBlockState(pos), shell.defaultBlockState(), "Unpot restores its shell");
                test.assertTrue(player.getInventory().contains(new ItemStack(content)), "Unpot returns the exact plant to inventory");
            }
            tested++;
        }
        test.assertValueEqual(tested, 12, "Test each supported pot and its vanilla control");
        test.succeed();
    }

    @GameTest
    public void themedShellKeepsNativeSeedlingsAndCactusSeparateFromVanillaPots(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var hit = hit(pos);
        var shell = HubMaterialPots.item().getBlock();
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        for (var entry : HubMaterialPots.sources().entrySet()) {
            if (entry.getValue() == Blocks.FLOWER_POT) continue;
            var original = (FlowerPotBlock) entry.getValue();
            var themed = (FlowerPotBlock) BuiltInRegistries.BLOCK.getOptional(entry.getKey()).orElseThrow();
            var content = original.getPotted().asItem();
            test.assertValueEqual(themed.getPotted(), original.getPotted(), "The plant retains its native identity");
            test.assertValueEqual(themed.asItem(), Items.AIR, "The occupied pot has no separate item");
            for (var pot : List.of(original, themed)) {
                var base = pot == original ? Blocks.FLOWER_POT : shell;
                level.setBlockAndUpdate(pos, base.defaultBlockState());
                var held = new ItemStack(content);
                test.assertTrue(level.getBlockState(pos).useItemOn(held, level, player, InteractionHand.MAIN_HAND, hit)
                    .consumesAction() && held.isEmpty(), "Potting consumes one native plant");
                var state = level.getBlockState(pos);
                test.assertValueEqual(state, pot.defaultBlockState(), "Each shell selects its own plant pot");
                test.assertValueEqual(Block.getDrops(state, level, pos, null).stream().map(ItemStack::getItem)
                    .collect(Collectors.toSet()), Set.of(base.asItem(), content), "Drops preserve the shell and native plant");
                test.assertTrue(state.useWithoutItem(level, player, hit).consumesAction(), "Unpot succeeds");
                test.assertTrue(level.getBlockState(pos).is(base), "Unpot restores the same shell");
                test.assertTrue(player.getInventory().contains(new ItemStack(content)), "Unpot returns the native plant");
                player.getInventory().clearContent();
            }
        }
        test.succeed();
    }

    private static void assertOwnDrop(GameTestHelper test, BlockPos pos, BlockState state) {
        var drops = Block.getDrops(state, test.getLevel(), pos, null);
        test.assertTrue(drops.size() == 1 && drops.getFirst().is(state.getBlock().asItem()) && drops.getFirst().getCount() == 1,
            "Native loot drops exactly one of its own plant item");
    }

    private static void fertilize(GameTestHelper test, BlockPos pos) {
        var meal = new ItemStack(Items.BONE_MEAL);
        test.assertTrue(BoneMealItem.growCrop(meal, test.getLevel(), pos) && meal.isEmpty(), "Tall flower consumes exactly one bone meal");
    }

    private static void place(GameTestHelper test, Player player, BlockPos support, Block plant) {
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(plant));
        test.assertTrue(plant.asItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit(support))).consumesAction(),
            "Native BlockItem places " + plant);
    }

    private static BlockHitResult hit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
    }

    private static BlockState upper(Block plant) {
        return plant.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER);
    }

    private static Block variant(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + name)).orElseThrow();
    }
}
