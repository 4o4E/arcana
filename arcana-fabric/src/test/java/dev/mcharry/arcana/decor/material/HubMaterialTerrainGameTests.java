package dev.mcharry.arcana.decor.material;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.NetherrackBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** Exact native pairs for a narrow, explicit terrain edit policy. */
public final class HubMaterialTerrainGameTests {
    private static final BlockPos REL = new BlockPos(3, 2, 3);
    private static final List<String> TERRAIN = List.of("dirt", "grass_block", "netherrack", "snow_block",
            "granite", "polished_granite", "purpur_block", "prismarine", "dark_prismarine", "smooth_quartz",
            "end_stone", "sea_lantern", "sand", "red_sand", "gravel", "snow", "oak_leaves", "spruce_leaves",
            "birch_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "spruce_wood", "spruce_log",
            "stripped_spruce_wood", "stripped_spruce_log", "fern", "short_grass");

    @GameTest(skyAccess = true, maxTicks = 60)
    public void nativeTerrainStatesAndBehavior(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(REL);
        var pairs = new ArrayList<String>();
        for (var name : TERRAIN) {
            var sourceId = Identifier.withDefaultNamespace(name);
            var targetId = Identifier.fromNamespaceAndPath("arcana", "hub_material/" + name);
            var source = BuiltInRegistries.BLOCK.getOptional(sourceId).orElseThrow();
            var target = BuiltInRegistries.BLOCK.getOptional(targetId).orElseThrow();
            test.assertTrue(source != target && source.getClass() == target.getClass(), "Real native alternative: " + name);
            test.assertValueEqual(source.getStateDefinition().getPossibleStates().size(),
                    target.getStateDefinition().getPossibleStates().size(), "Same native state cardinality: " + name);
            var tags = source.builtInRegistryHolder().tags()
                    .filter(tag -> tag.location().getNamespace().equals("minecraft")).collect(Collectors.toSet());
            var targetTags = target.builtInRegistryHolder().tags()
                    .filter(tag -> tag.location().getNamespace().equals("minecraft")).collect(Collectors.toSet());
            test.assertValueEqual(targetTags, tags, "No lost native block tags: " + name);
            for (var left : source.getStateDefinition().getPossibleStates()) {
                var right = target.withPropertiesOf(left);
                if (!left.getFluidState().isEmpty()) continue;
                var sourceName = exact(left, sourceId);
                var targetName = exact(right, targetId);
                test.assertValueEqual(sourceName.substring(sourceId.toString().length()),
                        targetName.substring(targetId.toString().length()), "Complete properties: " + name);
                test.assertTrue(!left.hasBlockEntity() && !right.hasBlockEntity() && left.getFluidState().isEmpty()
                        && right.getFluidState().isEmpty() && !left.isSignalSource() && !right.isSignalSource()
                        && !left.hasAnalogOutputSignal() && !right.hasAnalogOutputSignal(), "No stored machine/fluid state: " + name);
                test.assertValueEqual(right.isRandomlyTicking(), left.isRandomlyTicking(), "Native tick policy: " + name);
                test.assertTrue(!Shapes.joinIsNotEmpty(left.getCollisionShape(level, pos), right.getCollisionShape(level, pos),
                        BooleanOp.NOT_SAME), "Unchanged collision: " + name);
                test.assertTrue(!Shapes.joinIsNotEmpty(left.getBlockSupportShape(level, pos), right.getBlockSupportShape(level, pos),
                        BooleanOp.NOT_SAME), "Unchanged support: " + name);
                for (var face : Direction.values()) {
                    test.assertValueEqual(right.isFaceSturdy(level, pos, face, SupportType.FULL),
                            left.isFaceSturdy(level, pos, face, SupportType.FULL), "Unchanged face support: " + name);
                }
                test.assertValueEqual(right.isSolidRender(), left.isSolidRender(), "Unchanged solid render: " + name);
                test.assertValueEqual(right.isRedstoneConductor(level, pos), left.isRedstoneConductor(level, pos), "Unchanged redstone conductor: " + name);
                test.assertValueEqual(right.getDestroySpeed(level, pos), left.getDestroySpeed(level, pos), "Unchanged hardness: " + name);
                test.assertValueEqual(right.getLightDampening(), left.getLightDampening(), "Unchanged opacity: " + name);
                test.assertValueEqual(right.getLightEmission(), left.getLightEmission(), "Unchanged light: " + name);
                for (var height : Heightmap.Types.values()) {
                    test.assertValueEqual(height.isOpaque().test(right), height.isOpaque().test(left), "Unchanged heightmap: " + name);
                }
                var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, right).getOrThrow();
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), right, "Native palette codec route: " + name);
                pairs.add(sourceName + " " + targetName);
            }
            if (target instanceof ColoredFallingBlock falling && source instanceof ColoredFallingBlock original) {
                test.assertValueEqual(falling.getDustColor(target.defaultBlockState(), level, pos),
                        original.getDustColor(source.defaultBlockState(), level, pos), "Native falling dust: " + name);
                level.setBlockAndUpdate(pos, target.defaultBlockState());
                test.assertTrue(level.getBlockTicks().hasScheduledTick(pos, target), "Native falling material schedules itself: " + name);
                level.removeBlock(pos, false);
            }
            if (target instanceof LeavesBlock) {
                level.setBlockAndUpdate(pos.east(), Blocks.OAK_LOG.defaultBlockState());
                level.setBlockAndUpdate(pos, target.defaultBlockState());
                var leaf = level.getBlockState(pos);
                leaf.tick(level, pos, RandomSource.create(11));
                test.assertBlockProperty(REL, LeavesBlock.DISTANCE, 1);
                test.assertBlockPresent(target, REL);
                level.removeBlock(pos, false);
                level.removeBlock(pos.east(), false);
            }
        }

        var dirt = variant("dirt");
        var grass = variant("grass_block");
        var snow = variant("snow_block");
        var netherrack = (NetherrackBlock) variant("netherrack");
        for (var soil : List.of(Blocks.DIRT, dirt)) {
            level.setBlockAndUpdate(pos, soil.defaultBlockState());
            useTool(test, pos, Items.IRON_SHOVEL);
            test.assertBlockPresent(Blocks.DIRT_PATH, REL);
            level.setBlockAndUpdate(pos, soil.defaultBlockState());
            useTool(test, pos, Items.IRON_HOE);
            test.assertBlockPresent(Blocks.FARMLAND, REL);
        }
        level.setBlockAndUpdate(pos, grass.defaultBlockState());
        level.setBlockAndUpdate(pos.above(), snow.defaultBlockState());
        test.assertBlockProperty(REL, SnowyBlock.SNOWY, true);
        level.setBlockAndUpdate(pos.above(), Blocks.WATER.defaultBlockState());
        level.getBlockState(pos).randomTick(level, pos, RandomSource.create(12));
        test.assertBlockPresent(dirt, REL);
        level.setBlockAndUpdate(pos.above(), Blocks.AIR.defaultBlockState());
        test.assertTrue(level.getFluidState(pos.above()).isEmpty(), "The previous water fixture is removed");

        level.setBlockAndUpdate(pos, netherrack.defaultBlockState());
        level.setBlockAndUpdate(pos.north(), Blocks.CRIMSON_NYLIUM.defaultBlockState());
        test.assertTrue(netherrack.isValidBonemealTarget(level, pos, netherrack.defaultBlockState(), BonemealSource.INTERACTION),
                "Native nylium remains a valid bonemeal neighbor");
        netherrack.performBonemeal(level, RandomSource.create(20), pos, netherrack.defaultBlockState(), BonemealSource.INTERACTION);
        test.assertBlockPresent(Blocks.CRIMSON_NYLIUM, REL);
        level.removeBlock(pos.north(), false);
        var seed = eastSpreadSeed();
        test.runAfterDelay(8, () -> {
            test.assertTrue(level.getMaxLocalRawBrightness(pos.above()) >= 9, "Test source has light for native grass spread");
            level.setBlockAndUpdate(pos, grass.defaultBlockState());
            level.setBlockAndUpdate(pos.east(), Blocks.DIRT.defaultBlockState());
            level.getBlockState(pos).randomTick(level, pos, RandomSource.create(seed));
            test.assertBlockPresent(Blocks.GRASS_BLOCK, REL.east());
            level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(pos.east(), dirt.defaultBlockState());
            level.getBlockState(pos).randomTick(level, pos, RandomSource.create(seed));
            test.assertBlockPresent(grass, REL.east());
            if (Boolean.getBoolean("arcana.hub.native.registry")) {
                pairs.stream().sorted().forEach(pair -> System.out.println("ARCANA_HUB_NATIVE_TERRAIN_PAIR " + pair));
                System.out.println("ARCANA_HUB_NATIVE_TERRAIN_OK " + pairs.size());
            }
            test.succeed();
        });
    }

    private static void useTool(GameTestHelper test, BlockPos pos, Item tool) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var stack = new ItemStack(tool);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(Direction.UP, 0.5), Direction.UP, pos, false);
        test.assertTrue(stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(), "Native tool action: " + tool);
    }

    private static long eastSpreadSeed() {
        for (long seed = 0; seed < 5000; seed++) {
            var rng = RandomSource.create(seed);
            if (rng.nextInt(3) == 2 && rng.nextInt(5) == 3 && rng.nextInt(3) == 1) return seed;
        }
        throw new AssertionError("No deterministic native spread seed");
    }

    private static Block variant(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + name)).orElseThrow();
    }

    private static String exact(BlockState state, Identifier id) {
        return id + (state.getProperties().isEmpty() ? "" : state.getProperties().stream()
                .map(p -> p.getName() + "=" + value(state, p)).sorted().collect(Collectors.joining(",", "[", "]")));
    }

    private static <T extends Comparable<T>> String value(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
