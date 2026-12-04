package dev.mcharry.arcana.decor.material.circuit;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.WeightedPressurePlateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class HubMaterialCircuitGameTests {
    private static final Set<String> IDS = Set.of("acacia_button", "acacia_pressure_plate", "birch_button",
        "birch_pressure_plate", "crimson_pressure_plate", "dark_oak_button", "dark_oak_pressure_plate",
        "heavy_weighted_pressure_plate", "jungle_pressure_plate", "lever", "light_weighted_pressure_plate",
        "oak_button", "oak_pressure_plate", "redstone_lamp", "redstone_torch", "redstone_wall_torch",
        "redstone_wire", "repeater", "spruce_button", "stone_button", "stone_pressure_plate", "warped_pressure_plate");

    @GameTest
    public void exactNativeCircuitClassesStatesAndItems(GameTestHelper test) {
        var sources = HubMaterialCircuits.sources();
        test.assertValueEqual(sources.keySet(), IDS.stream().map(HubMaterialCircuitGameTests::id).collect(Collectors.toSet()),
            "Exact occupied and changed circuit source scope");
        test.assertValueEqual(HubMaterialCircuits.items().size(), 21, "Only the wall torch shares its item");
        var level = test.getLevel();
        var at = test.absolutePos(new BlockPos(2, 2, 2));
        int count = 0;
        for (var entry : sources.entrySet()) {
            Block vanilla = entry.getValue();
            Block arcana = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            String label = entry.getKey().toString();
            test.assertTrue(vanilla != arcana && vanilla.getClass() == arcana.getClass(), label + " exact native block class");
            test.assertValueEqual(vanilla.withPropertiesOf(arcana.defaultBlockState()), vanilla.defaultBlockState(), label + " native default");
            test.assertValueEqual(arcana.getStateDefinition().getPossibleStates().size(), vanilla.getStateDefinition().getPossibleStates().size(),
                label + " full native state product");
            if (vanilla == Blocks.REDSTONE_WALL_TORCH) {
                test.assertFalse(BuiltInRegistries.ITEM.containsKey(entry.getKey()), label + " no wall item ID");
                test.assertValueEqual(arcana.asItem(), variant("redstone_torch").asItem(), label + " shared standing item");
                test.assertValueEqual(arcana.getLootTable(), variant("redstone_torch").getLootTable(), label + " shared loot");
            } else {
                test.assertTrue(arcana.asItem() != vanilla.asItem() && HubMaterialCircuits.items().contains(arcana.asItem()), label + " distinct item");
                test.assertValueEqual(BuiltInRegistries.ITEM.getKey(arcana.asItem()), entry.getKey(), label + " item ID");
            }
            for (var source : vanilla.getStateDefinition().getPossibleStates()) {
                var state = arcana.withPropertiesOf(source);
                test.assertValueEqual(vanilla.withPropertiesOf(state), source, label + " native property round trip");
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow())
                    .getOrThrow(), state, label + " serialized state");
                test.assertValueEqual(state.getLightEmission(), source.getLightEmission(), label + " state-driven light");
                for (Direction direction : Direction.values()) {
                    test.assertValueEqual(state.getSignal(level, at, direction), source.getSignal(level, at, direction), label + " weak " + direction);
                    test.assertValueEqual(state.getDirectSignal(level, at, direction), source.getDirectSignal(level, at, direction), label + " direct " + direction);
                }
                count++;
            }
        }
        test.assertValueEqual(count, 1588, "Total exact native circuit states");
        test.assertTrue(variant("redstone_torch").asItem() instanceof StandingAndWallBlockItem, "Native two-form torch item");
        var trim = new ItemStack(Items.REDSTONE).get(DataComponents.PROVIDES_TRIM_MATERIAL);
        test.assertTrue(trim != null, "Native redstone dust has trim material");
        test.assertValueEqual(new ItemStack(variant("redstone_wire")).get(DataComponents.PROVIDES_TRIM_MATERIAL), trim, "Wire dust item retains trim component");
        test.assertFalse(BuiltInRegistries.BLOCK.containsKey(id("jungle_button")), "Jungle button owned by hub_extended");
        test.assertFalse(BuiltInRegistries.BLOCK.containsKey(id("redstone_block")), "Redstone block owned by hub_restored");
        test.succeed();
    }

    @GameTest(maxTicks = 25)
    public void sharedTorchItemPlacesBothFormsAndNativeTicksInvert(GameTestHelper test) {
        var floor = new BlockPos(1, 2, 1);
        var wall = new BlockPos(3, 2, 3);
        var standing = variant("redstone_torch");
        var hanging = variant("redstone_wall_torch");
        test.setBlock(floor.below(), Blocks.STONE);
        test.setBlock(wall.west(), Blocks.STONE);
        placeFromItem(test, standing.asItem(), floor.below(), Direction.UP);
        placeFromItem(test, standing.asItem(), wall.west(), Direction.EAST);
        test.assertBlockPresent(standing, floor);
        test.assertBlockPresent(hanging, wall);
        test.assertBlockProperty(wall, RedstoneWallTorchBlock.FACING, Direction.EAST);
        assertTorch(test, floor, true);
        assertTorch(test, wall, true);
        test.setBlock(floor.below(), Blocks.REDSTONE_BLOCK);
        test.setBlock(wall.west(), Blocks.REDSTONE_BLOCK);
        assertScheduled(test, floor, standing);
        assertScheduled(test, wall, hanging);
        test.startSequence().thenExecuteAfter(3, () -> {
            assertTorch(test, floor, false);
            assertTorch(test, wall, false);
            test.setBlock(floor.below(), Blocks.STONE);
            test.setBlock(wall.west(), Blocks.STONE);
            assertScheduled(test, floor, standing);
            assertScheduled(test, wall, hanging);
        }).thenExecuteAfter(3, () -> {
            assertTorch(test, floor, true);
            assertTorch(test, wall, true);
            test.setBlock(wall.west(), Blocks.AIR);
            test.assertBlockPresent(Blocks.AIR, wall);
            test.assertBlockPresent(standing, floor);
        }).thenSucceed();
    }

    @GameTest(maxTicks = 30)
    public void mixedDustClimbsAttenuatesAndFullyDischarges(GameTestHelper test) {
        var first = new BlockPos(1, 2, 2);
        var second = first.east();
        var climb = second.east().above();
        var last = climb.east();
        var dust = variant("redstone_wire");
        List.of(first, second, climb, last).forEach(pos -> test.setBlock(pos.below(), Blocks.STONE));
        placeFromItem(test, dust.asItem(), first.below(), Direction.UP);
        test.setBlock(second, Blocks.REDSTONE_WIRE);
        test.setBlock(climb, dust);
        test.setBlock(last, Blocks.REDSTONE_WIRE);
        test.assertBlockPresent(dust, first);
        test.assertBlockProperty(second, RedstoneWireBlock.EAST, RedstoneSide.UP);
        test.assertBlockProperty(climb, RedstoneWireBlock.WEST, RedstoneSide.SIDE);
        test.setBlock(first.west(), Blocks.REDSTONE_BLOCK);
        test.startSequence().thenExecuteAfter(2, () -> {
            assertDust(test, first, second, climb, last, 15, 14, 13, 12);
            test.setBlock(first.west(), Blocks.AIR);
        }).thenExecuteAfter(2, () -> {
            assertDust(test, first, second, climb, last, 0, 0, 0, 0);
            test.setBlock(last.above(), Blocks.REDSTONE_BLOCK);
        }).thenExecuteAfter(2, () -> {
            assertDust(test, first, second, climb, last, 12, 13, 14, 15);
            test.setBlock(last.above(), Blocks.AIR);
        }).thenExecuteAfter(2, () -> assertDust(test, first, second, climb, last, 0, 0, 0, 0)).thenSucceed();
    }

    @GameTest(maxTicks = 60)
    public void repeaterReadsReplacementDustAndNativeSideLock(GameTestHelper test) {
        var lanes = List.of(
            new RepeaterLane(new BlockPos(3, 2, 6), Blocks.REDSTONE_WIRE, Blocks.REPEATER, Blocks.REDSTONE_LAMP),
            new RepeaterLane(new BlockPos(3, 2, 2), variant("redstone_wire"), variant("repeater"), variant("redstone_lamp")));
        for (var lane : lanes) {
            List.of(lane.relay(), lane.input(), lane.upstream(), lane.lock()).forEach(pos -> test.setBlock(pos.below(), Blocks.STONE));
            test.setBlock(lane.upstream(), Blocks.REDSTONE_WIRE);
            test.setBlock(lane.input(), lane.wire());
            test.setBlock(lane.lock(), Blocks.REPEATER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
            test.setBlock(lane.relay(), lane.repeater().defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST));
            test.setBlock(lane.lamp(), lane.lampBlock());
            test.useBlock(lane.relay());
            test.assertBlockProperty(lane.relay(), RepeaterBlock.DELAY, 2);
            test.setBlock(lane.upstream().west(), Blocks.REDSTONE_BLOCK);
            test.assertBlockProperty(lane.input(), RedstoneWireBlock.POWER, 14);
            test.assertValueEqual(test.getLevel().getControlInputSignal(test.absolutePos(lane.input()), Direction.DOWN, false), 14,
                "Raw dust is recognized as a comparator control input despite downward output being zero");
            assertScheduled(test, lane.relay(), lane.repeater());
            test.assertBlockProperty(lane.relay(), DiodeBlock.POWERED, false);
        }
        test.startSequence().thenExecuteAfter(5, () -> lanes.forEach(lane -> {
            test.assertBlockProperty(lane.relay(), DiodeBlock.POWERED, true);
            test.assertBlockProperty(lane.lamp(), RedstoneLampBlock.LIT, true);
            test.setBlock(lane.lock().north(), Blocks.REDSTONE_BLOCK);
        })).thenExecuteAfter(3, () -> lanes.forEach(lane -> {
            test.assertBlockProperty(lane.relay(), RepeaterBlock.LOCKED, true);
            test.setBlock(lane.upstream().west(), Blocks.AIR);
        })).thenExecuteAfter(5, () -> lanes.forEach(lane -> {
            test.assertBlockProperty(lane.input(), RedstoneWireBlock.POWER, 0);
            test.assertBlockProperty(lane.relay(), DiodeBlock.POWERED, true);
            test.setBlock(lane.lock().north(), Blocks.AIR);
            assertScheduled(test, lane.lock(), Blocks.REPEATER);
        })).thenExecuteAfter(5, () -> lanes.forEach(lane -> {
            // Side repeater falls two ticks after its input is removed; the main relay then waits four more.
            test.assertBlockProperty(lane.lock(), DiodeBlock.POWERED, false);
            test.assertBlockProperty(lane.relay(), RepeaterBlock.LOCKED, false);
            test.assertBlockProperty(lane.relay(), DiodeBlock.POWERED, true);
            assertScheduled(test, lane.relay(), lane.repeater());
        })).thenExecuteAfter(2, () -> lanes.forEach(lane -> {
            test.assertBlockProperty(lane.relay(), DiodeBlock.POWERED, false);
            test.assertBlockProperty(lane.lamp(), RedstoneLampBlock.LIT, true);
            assertScheduled(test, lane.lamp(), lane.lampBlock());
        })).thenExecuteAfter(5, () -> lanes.forEach(lane ->
            test.assertBlockProperty(lane.lamp(), RedstoneLampBlock.LIT, false))).thenSucceed();
    }

    private record RepeaterLane(BlockPos relay, Block wire, Block repeater, Block lampBlock) {
        BlockPos input() { return relay.west(); }
        BlockPos upstream() { return relay.west(2); }
        BlockPos lock() { return relay.north(); }
        BlockPos lamp() { return relay.east(); }
    }

    @GameTest(maxTicks = 45)
    public void buttonsHaveNativeReleaseDurationsAndLeverPersists(GameTestHelper test) {
        var stone = new BlockPos(1, 2, 1);
        var wood = new BlockPos(3, 2, 1);
        var lever = new BlockPos(3, 2, 3);
        var stoneButton = variant("stone_button");
        var woodButton = variant("oak_button");
        var leverBlock = variant("lever");
        buttonOrLever(test, stone, stoneButton);
        buttonOrLever(test, wood, woodButton);
        buttonOrLever(test, lever, leverBlock);
        for (var pos : List.of(stone, wood, lever)) {
            test.useBlock(pos);
            assertAttachedOutput(test, pos, 15);
        }
        assertScheduled(test, stone, stoneButton);
        assertScheduled(test, wood, woodButton);
        test.startSequence().thenExecuteAfter(22, () -> {
            assertAttachedOutput(test, stone, 0);
            assertAttachedOutput(test, wood, 15);
            assertAttachedOutput(test, lever, 15);
        }).thenExecuteAfter(10, () -> {
            assertAttachedOutput(test, wood, 0);
            assertAttachedOutput(test, lever, 15);
            test.useBlock(lever);
            test.assertBlockProperty(lever, LeverBlock.POWERED, false);
            assertAttachedOutput(test, lever, 0);
        }).thenSucceed();
    }

    @GameTest(maxTicks = 65)
    public void pressurePlatesCountNativeEntitiesAndReleaseByTick(GameTestHelper test) {
        var wood = new BlockPos(1, 2, 1);
        var stone = new BlockPos(3, 2, 1);
        var light = new BlockPos(1, 2, 3);
        var heavy = new BlockPos(3, 2, 3);
        var paths = List.of("oak_pressure_plate", "stone_pressure_plate", "light_weighted_pressure_plate", "heavy_weighted_pressure_plate");
        var positions = List.of(wood, stone, light, heavy);
        for (int i = 0; i < paths.size(); i++) {
            test.setBlock(positions.get(i).below(), Blocks.STONE);
            test.setBlock(positions.get(i), variant(paths.get(i)));
        }
        var entities = List.of(dropOnPlate(test, wood, Items.STICK), dropOnPlate(test, stone, Items.STICK),
            dropOnPlate(test, light, Items.STICK), dropOnPlate(test, light, Items.PAPER),
            dropOnPlate(test, heavy, Items.STICK), dropOnPlate(test, heavy, Items.PAPER));
        test.startSequence().thenExecuteAfter(4, () -> {
            test.assertBlockProperty(wood, PressurePlateBlock.POWERED, true);
            test.assertBlockProperty(stone, PressurePlateBlock.POWERED, false);
            test.assertBlockProperty(light, WeightedPressurePlateBlock.POWER, 2);
            test.assertBlockProperty(heavy, WeightedPressurePlateBlock.POWER, 1);
            assertScheduled(test, wood, variant("oak_pressure_plate"));
            assertScheduled(test, light, variant("light_weighted_pressure_plate"));
            assertAttachedOutput(test, wood, 15);
            assertAttachedOutput(test, light, 2);
            entities.forEach(entity -> entity.discard());
        }).thenExecuteAfter(24, () -> {
            test.assertBlockProperty(wood, PressurePlateBlock.POWERED, false);
            test.assertBlockProperty(light, WeightedPressurePlateBlock.POWER, 0);
            test.assertBlockProperty(heavy, WeightedPressurePlateBlock.POWER, 0);
        }).thenSucceed();
    }

    private static void assertDust(GameTestHelper test, BlockPos a, BlockPos b, BlockPos c, BlockPos d, int p, int q, int r, int s) {
        test.assertBlockProperty(a, RedstoneWireBlock.POWER, p);
        test.assertBlockProperty(b, RedstoneWireBlock.POWER, q);
        test.assertBlockProperty(c, RedstoneWireBlock.POWER, r);
        test.assertBlockProperty(d, RedstoneWireBlock.POWER, s);
    }

    private static void assertTorch(GameTestHelper test, BlockPos pos, boolean lit) {
        test.assertBlockProperty(pos, RedstoneTorchBlock.LIT, lit);
        var state = test.getBlockState(pos);
        int power = lit ? 15 : 0;
        test.assertValueEqual(state.getDirectSignal(test.getLevel(), test.absolutePos(pos), Direction.DOWN), power, "Torch powers upward");
        test.assertValueEqual(state.getSignal(test.getLevel(), test.absolutePos(pos), Direction.NORTH), power, "Torch signals sideways");
    }

    private static void assertScheduled(GameTestHelper test, BlockPos pos, Block block) {
        test.assertTrue(test.getLevel().getBlockTicks().hasScheduledTick(test.absolutePos(pos), block), "Scheduled tick owns " + block);
    }

    private static void assertAttachedOutput(GameTestHelper test, BlockPos pos, int power) {
        var at = test.absolutePos(pos);
        var state = test.getBlockState(pos);
        test.assertValueEqual(state.getSignal(test.getLevel(), at, Direction.NORTH), power, "Weak circuit output");
        test.assertValueEqual(state.getDirectSignal(test.getLevel(), at, Direction.UP), power, "Direct circuit output into support");
    }

    private static void buttonOrLever(GameTestHelper test, BlockPos pos, Block block) {
        test.setBlock(pos.below(), Blocks.STONE);
        test.setBlock(pos, block.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR));
        test.assertTrue(block instanceof ButtonBlock || block instanceof LeverBlock, "Native switch block");
    }

    private static net.minecraft.world.entity.item.ItemEntity dropOnPlate(GameTestHelper test, BlockPos pos, Item item) {
        var entity = test.spawnItem(item, new Vec3(pos.getX() + 0.5, pos.getY() + 0.1, pos.getZ() + 0.5));
        entity.setNeverPickUp();
        entity.setDeltaMovement(Vec3.ZERO);
        return entity;
    }

    private static void placeFromItem(GameTestHelper test, Item item, BlockPos support, Direction face) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        if (face == Direction.UP) player.setXRot(85);
        else player.setYRot(face.getOpposite().toYRot());
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
        var at = test.absolutePos(support);
        var hit = new BlockHitResult(Vec3.atCenterOf(at).add(face.getStepX() * .5, face.getStepY() * .5, face.getStepZ() * .5), face, at, false);
        test.assertTrue(player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(),
            "Native item places on " + face);
    }

    private static Block variant(String path) {
        return BuiltInRegistries.BLOCK.getOptional(id(path)).orElseThrow();
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }
}
