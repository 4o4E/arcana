package dev.mcharry.arcana.decor.restored;

import static dev.mcharry.arcana.decor.restored.RestoredBlockAssertions.SAMPLE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HALF;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class RestoredTrapdoorGameTests {
    static final List<String> PATHS = List.of("oak_trapdoor", "jungle_trapdoor", "acacia_trapdoor", "dark_oak_trapdoor",
            "spruce_trapdoor", "birch_trapdoor", "iron_trapdoor");

    @GameTest
    public void all448TrapdoorStatesMatchVanilla(GameTestHelper test) {
        int pairs = 0;
        for (var path : PATHS) {
            var pair = RestoredBlockAssertions.pair(test, path);
            RestoredBlockAssertions.sameTags(test, pair, RestoredBlockAssertions.MOTION_TAGS);
            RestoredBlockAssertions.sameTags(test, pair, List.of(BlockTags.TRAPDOORS, BlockTags.WOODEN_TRAPDOORS,
                    BlockTags.MINEABLE_WITH_AXE, BlockTags.MINEABLE_WITH_PICKAXE));
            pairs += RestoredBlockAssertions.compareStates(test, pair, 64);
        }
        test.assertValueEqual(pairs, 448, "Vanilla-to-Arcana trapdoor state pairs");
        test.succeed();
    }

    @GameTest
    public void itemPlacementMatchesVanilla(GameTestHelper test) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var placements = List.of(
                new Placement(Direction.UP, .0, Direction.NORTH, Direction.SOUTH, Half.BOTTOM, false, false),
                new Placement(Direction.DOWN, 1, Direction.EAST, Direction.WEST, Half.TOP, false, false),
                new Placement(Direction.NORTH, .25, Direction.EAST, Direction.NORTH, Half.BOTTOM, false, false),
                new Placement(Direction.EAST, .75, Direction.NORTH, Direction.EAST, Half.TOP, true, false),
                new Placement(Direction.SOUTH, .25, Direction.NORTH, Direction.SOUTH, Half.BOTTOM, true, true),
                new Placement(Direction.WEST, .75, Direction.SOUTH, Direction.WEST, Half.TOP, false, true));
        for (var path : PATHS) {
            var pair = RestoredBlockAssertions.pair(test, path);
            for (var placement : placements) {
                var vanilla = place(test, player, pair.vanilla(), placement);
                var restored = place(test, player, pair.restored(), placement);
                test.assertValueEqual(RestoredBlockAssertions.properties(restored), RestoredBlockAssertions.properties(vanilla),
                        path + " state after item placement " + placement);
            }
        }
        test.succeed();
    }

    @GameTest
    public void handAndLeverSwitchWetAndDryTrapdoors(GameTestHelper test) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        for (var path : PATHS) {
            var pair = RestoredBlockAssertions.pair(test, path);
            boolean manual = !path.equals("iron_trapdoor");
            for (var block : List.of(pair.vanilla(), pair.restored())) {
                for (boolean wet : new boolean[] {false, true}) {
                    var placement = new Placement(Direction.EAST, .25, Direction.NORTH, Direction.EAST, Half.BOTTOM, wet, false);
                    place(test, player, block, placement);
                    player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    assertDoor(test, SAMPLE, block, false, false, wet);
                    test.useBlock(SAMPLE, player);
                    assertDoor(test, SAMPLE, block, manual, false, wet);
                    test.useBlock(SAMPLE, player);
                    assertDoor(test, SAMPLE, block, false, false, wet);

                    BlockPos lever = SAMPLE.above();
                    addCeilingLever(test, lever);
                    test.pullLever(lever);
                    assertDoor(test, SAMPLE, block, true, true, wet);
                    test.pullLever(lever);
                    assertDoor(test, SAMPLE, block, false, false, wet);
                }
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks = 25)
    public void placedSourceWaterSurvivesScheduledFluidTicks(GameTestHelper test) {
        var pair = RestoredBlockAssertions.pair(test, "iron_trapdoor");
        var first = new BlockPos(1, 2, 2);
        var second = new BlockPos(3, 2, 2);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var placement = new Placement(Direction.EAST, .25, Direction.NORTH, Direction.EAST, Half.BOTTOM, true, false);
        prepareAndPlace(test, player, pair.vanilla(), first, placement);
        prepareAndPlace(test, player, pair.restored(), second, placement);
        for (var pos : List.of(first, second)) {
            addCeilingLever(test, pos.above());
            test.pullLever(pos.above());
        }
        test.runAtTickTime(8, () -> {
            assertDoor(test, first, pair.vanilla(), true, true, true);
            assertDoor(test, second, pair.restored(), true, true, true);
            test.pullLever(first.above());
            test.pullLever(second.above());
        });
        test.runAtTickTime(16, () -> {
            assertDoor(test, first, pair.vanilla(), false, false, true);
            assertDoor(test, second, pair.restored(), false, false, true);
            test.succeed();
        });
    }

    private record Placement(Direction face, double height, Direction looking, Direction facing, Half half, boolean wet, boolean powered) {}

    private static BlockState place(GameTestHelper test, Player player, Block block, Placement placement) {
        return prepareAndPlace(test, player, block, SAMPLE, placement);
    }

    private static BlockState prepareAndPlace(GameTestHelper test, Player player, Block block, BlockPos pos, Placement placement) {
        test.setBlock(pos, Blocks.AIR);
        for (var direction : Direction.values()) {
            test.setBlock(pos.relative(direction), direction == Direction.UP ? Blocks.AIR : Blocks.STONE);
        }
        test.setBlock(pos.above(2), Blocks.AIR);
        var support = pos.relative(placement.face.getOpposite());
        test.setBlock(support, Blocks.STONE);
        if (placement.powered) {
            test.setBlock(pos.relative(placement.face == Direction.SOUTH ? Direction.EAST : Direction.NORTH), Blocks.REDSTONE_BLOCK);
        }
        if (placement.wet) {
            test.setBlock(pos, Blocks.WATER);
            test.assertTrue(test.getLevel().getFluidState(test.absolutePos(pos)).isSource(), "Fixture starts with actual source water");
        }
        test.assertTrue(block.asItem() instanceof BlockItem item && item.getBlock() == block, block + " owns its placement item");
        player.setYRot(placement.looking.toYRot());
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block));
        var face = placement.face;
        var origin = test.absolutePos(pos);
        var point = new Vec3(origin.getX() + .5 - .5 * face.getStepX(), origin.getY() + placement.height,
                origin.getZ() + .5 - .5 * face.getStepZ());
        var hit = new BlockHitResult(point, face, test.absolutePos(support), false);
        var result = player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        test.assertTrue(result.consumesAction(), block + " placed from item on " + face);
        test.assertBlockPresent(block, pos);
        var state = test.getBlockState(pos);
        test.assertValueEqual(state.getValue(HORIZONTAL_FACING), placement.facing, block + " placed facing");
        test.assertValueEqual(state.getValue(HALF), placement.half, block + " placed half");
        test.assertValueEqual(state.getValue(WATERLOGGED), placement.wet, block + " placed waterlogging");
        test.assertValueEqual(state.getValue(POWERED), placement.powered, block + " placed powered");
        test.assertValueEqual(state.getValue(OPEN), placement.powered, block + " placed open");
        return state;
    }

    private static void addCeilingLever(GameTestHelper test, BlockPos lever) {
        test.setBlock(lever.above(), Blocks.STONE);
        test.setBlock(lever, Blocks.LEVER.defaultBlockState().setValue(ATTACH_FACE, AttachFace.CEILING));
    }

    private static void assertDoor(GameTestHelper test, BlockPos pos, Block block, boolean open, boolean powered, boolean wet) {
        test.assertBlockPresent(block, pos);
        test.assertBlockProperty(pos, OPEN, open);
        test.assertBlockProperty(pos, POWERED, powered);
        test.assertBlockProperty(pos, WATERLOGGED, wet);
        var level = test.getLevel();
        var origin = test.absolutePos(pos);
        var fluid = level.getFluidState(origin);
        test.assertTrue(wet ? fluid.is(Fluids.WATER) && fluid.isSource() : fluid.isEmpty(), block + " real fluid after switch");
        var center = new AABB(.45, .05, .45, .55, .14, .55).move(origin);
        var westEdge = new AABB(.04, .4, .45, .12, .6, .55).move(origin);
        var eastEdge = new AABB(.88, .4, .45, .96, .6, .55).move(origin);
        test.assertValueEqual(level.noBlockCollision(null, center), open, block + " passage above bottom plane");
        int collidingEdges = (level.noBlockCollision(null, westEdge) ? 0 : 1) + (level.noBlockCollision(null, eastEdge) ? 0 : 1);
        test.assertValueEqual(collidingEdges, open ? 1 : 0, block + " side panel collision");
    }
}
