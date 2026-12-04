package dev.mcharry.arcana.decor.extension;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HALF;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.PICKLES;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.STAIRS_SHAPE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

import com.mojang.serialization.Codec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class HubExtendedWorldGameTests {
    private static final BlockPos SAMPLE = new BlockPos(2, 2, 2);

    @GameTest
    public void extendedExactStatesAndNativePalette(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        var codec = PalettedContainerFactory.create(level.registryAccess()).blockStatesContainerCodec();
        int version = SharedConstants.getCurrentVersion().dataVersion().version();
        for (var entry : HubExtendedBlocks.sources().entrySet()) {
            Block vanilla = entry.getValue();
            Block arcana = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            var replacements = arcana.getStateDefinition().getPossibleStates().stream()
                    .collect(Collectors.toMap(HubExtendedWorldGameTests::properties, state -> state));
            test.assertTrue(arcana != Blocks.AIR && vanilla != arcana && vanilla.getClass().isInstance(arcana),
                    "Expected a distinct native replacement for " + vanilla);
            test.assertValueEqual(replacements.size(), vanilla.getStateDefinition().getPossibleStates().size(), "State count " + entry.getKey());
            test.assertValueEqual(properties(vanilla.defaultBlockState()), properties(arcana.defaultBlockState()),
                    "Default state " + entry.getKey());
            for (var oldState : vanilla.getStateDefinition().getPossibleStates()) {
                var next = replacements.get(properties(oldState));
                var label = name(oldState);
                test.assertTrue(next != null, "Missing exact state " + label);
                sameShape(test, oldState.getShape(level, pos), next.getShape(level, pos), label + " outline");
                sameShape(test, oldState.getCollisionShape(level, pos), next.getCollisionShape(level, pos), label + " collision");
                sameShape(test, oldState.getOcclusionShape(), next.getOcclusionShape(), label + " occlusion");
                sameShape(test, oldState.getBlockSupportShape(level, pos), next.getBlockSupportShape(level, pos), label + " support shape");
                test.assertValueEqual(next.getFluidState(), oldState.getFluidState(), label + " fluid");
                test.assertValueEqual(next.getLightEmission(), oldState.getLightEmission(), label + " light");
                test.assertValueEqual(next.getLightDampening(), oldState.getLightDampening(), label + " light dampening");
                for (Direction side : Direction.values()) {
                    sameShape(test, oldState.getFaceOcclusionShape(side), next.getFaceOcclusionShape(side), label + " face " + side);
                }
                for (var heightmap : Heightmap.Types.values()) {
                    test.assertValueEqual(heightmap.isOpaque().test(next), heightmap.isOpaque().test(oldState), label + " heightmap " + heightmap);
                }
                test.assertValueEqual(next.getDestroySpeed(level, pos), oldState.getDestroySpeed(level, pos), label + " hardness");
                test.assertValueEqual(next.requiresCorrectToolForDrops(), oldState.requiresCorrectToolForDrops(), label + " tool rule");
                verifyPalette(test, codec, oldState);
                verifyPalette(test, codec, next);
                System.out.println("ARCANA_HUB16_STATE " + version + " " + label + " " + name(next));
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks = 20)
    public void extendedStairsConnectToVanillaAndKeepWaterTicks(GameTestHelper test) {
        var level = test.getLevel();
        for (String path : List.of("acacia_stairs", "sandstone_stairs")) {
            Block old = BuiltInRegistries.BLOCK.getValue(Identifier.parse("minecraft:" + path));
            Block next = block(path);
            test.assertTrue(next instanceof StairBlock, "Real stair behavior " + path);
            for (Half half : Half.values()) {
                var center = next.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.NORTH)
                        .setValue(HALF, half).setValue(WATERLOGGED, true);
                var turn = old.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.WEST).setValue(HALF, half);
                test.setBlock(SAMPLE.north(), Blocks.AIR);
                test.setBlock(SAMPLE.south(), Blocks.AIR);
                test.setBlock(SAMPLE, center);
                test.setBlock(SAMPLE.north(), turn);
                test.assertValueEqual(test.getBlockState(SAMPLE).getValue(STAIRS_SHAPE), StairsShape.OUTER_LEFT,
                        path + " outside turn beside vanilla");
                test.setBlock(SAMPLE.north(), Blocks.AIR);
                test.setBlock(SAMPLE.south(), turn);
                test.assertValueEqual(test.getBlockState(SAMPLE).getValue(STAIRS_SHAPE), StairsShape.INNER_LEFT,
                        path + " inside turn beside vanilla");
                test.assertTrue(test.getBlockState(SAMPLE).getFluidState().isSource(), path + " keeps source water");
                test.assertTrue(level.getFluidTicks().hasScheduledTick(test.absolutePos(SAMPLE), Fluids.WATER), path + " schedules its water tick");
            }
        }
        test.runAtTickTime(12, () -> {
            test.assertTrue(test.getBlockState(SAMPLE).getFluidState().isSource(), "Source water survives the scheduled tick");
            System.out.println("ARCANA_HUB16_STAIRS_OK");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 85)
    public void extendedJungleButtonSuppliesSignalAndArrowHold(GameTestHelper test) {
        Block button = block("jungle_button");
        test.assertTrue(button instanceof ButtonBlock, "Real wooden button");
        var level = test.getLevel();
        var at = test.absolutePos(SAMPLE);
        var floor = button.defaultBlockState().setValue(ATTACH_FACE, AttachFace.FLOOR);
        test.setBlock(SAMPLE.below(), Blocks.STONE);
        test.setBlock(SAMPLE, floor);
        test.assertTrue(floor.canSurvive(level, at), "Supports the button on solid ground");
        test.useBlock(SAMPLE, test.makeMockPlayer(GameType.SURVIVAL));
        var powered = test.getBlockState(SAMPLE);
        test.assertTrue(powered.getValue(POWERED), "Use powers the real button");
        test.assertValueEqual(level.getSignal(at, Direction.UP), 15, "Native redstone signal");
        var arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.TRIGGERED);
        test.assertTrue(arrow != null, "Creates the test arrow");
        Vec3 center = powered.getShape(level, at).bounds().getCenter().add(at.getX(), at.getY(), at.getZ());
        arrow.snapTo(center, 0, 0);
        arrow.setNoGravity(true);
        arrow.setDeltaMovement(Vec3.ZERO);
        test.assertTrue(level.addFreshEntity(arrow), "Spawns the arrow inside the powered shape");
        test.runAtTickTime(36, () -> {
            test.assertTrue(test.getBlockState(SAMPLE).getValue(POWERED), "Wooden button stays on while an arrow is present");
            arrow.discard();
        });
        test.runAtTickTime(70, () -> {
            test.assertFalse(test.getBlockState(SAMPLE).getValue(POWERED), "Button releases after the arrow is removed");
            test.assertValueEqual(level.getSignal(at, Direction.UP), 0, "Released button no longer supplies redstone");
            System.out.println("ARCANA_HUB16_BUTTON_OK");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 22)
    public void extendedPicklesKeepSupportClusterLightAndWater(GameTestHelper test) {
        Block pickle = block("sea_pickle");
        test.assertTrue(pickle instanceof SeaPickleBlock, "Real sea pickle behavior");
        var level = test.getLevel();
        var at = test.absolutePos(SAMPLE);
        test.setBlock(SAMPLE.below(), Blocks.TUBE_CORAL_BLOCK);
        for (int count = 1; count <= 4; count++) {
            for (boolean water : new boolean[] {false, true}) {
                var state = pickle.defaultBlockState().setValue(PICKLES, count).setValue(WATERLOGGED, water);
                var old = Blocks.SEA_PICKLE.defaultBlockState().setValue(PICKLES, count).setValue(WATERLOGGED, water);
                test.setBlock(SAMPLE, state);
                test.assertTrue(state.canSurvive(level, at), "Firm support retains the pickle");
                test.assertValueEqual(test.getBlockState(SAMPLE).getValue(PICKLES), count, "Cluster count");
                test.assertValueEqual(state.getLightEmission(), old.getLightEmission(), "Cluster light matches vanilla");
                test.assertValueEqual(state.getFluidState().isSource(), water, "Only wet pickles contain source water");
            }
        }
        var east = SAMPLE.east();
        test.setBlock(east, Blocks.STONE);
        test.assertTrue(level.getFluidTicks().hasScheduledTick(at, Fluids.WATER), "Wet pickle schedules water on neighbor update");
        test.runAtTickTime(12, () -> {
            test.assertTrue(test.getBlockState(SAMPLE).getFluidState().isSource(), "Water remains after ticking");
            test.setBlock(SAMPLE.below(), Blocks.AIR);
            test.assertValueEqual(test.getBlockState(SAMPLE).is(pickle), false, "Without support the pickle is removed");
            System.out.println("ARCANA_HUB16_PICKLE_OK");
            test.succeed();
        });
    }

    @GameTest
    public void extendedContextFullFaceSupports(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        var codec = PalettedContainerFactory.create(level.registryAccess()).blockStatesContainerCodec();
        int version = SharedConstants.getCurrentVersion().dataVersion().version();
        int supported = 0;
        var seen = new java.util.HashSet<String>();
        try (var stream = HubExtendedWorldGameTests.class.getResourceAsStream("/arcana/hub16-context-support.txt")) {
            if (stream == null) throw new IllegalStateException("Missing the exact historical support candidates");
            for (String label : new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().toList()) {
                if (label.isBlank() || label.startsWith("#")) continue;
                var state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, label, false).blockState();
                test.assertTrue(seen.add(label) && label.equals(name(state)), "Support ID must be exact and unique: " + label);
                test.setBlock(SAMPLE, state);
                boolean full = !state.isAir() && !state.hasBlockEntity() && !state.isRandomlyTicking()
                        && state.getFluidState().isEmpty() && !state.isSignalSource() && !state.hasAnalogOutputSignal()
                        && !Shapes.joinIsNotEmpty(state.getCollisionShape(level, pos), Shapes.block(), BooleanOp.NOT_SAME);
                for (Direction face : Direction.values()) {
                    if (!full) break;
                    if (!state.isFaceSturdy(level, pos, face, SupportType.FULL)) {
                        full = false;
                        break;
                    }
                    var hand = face == Direction.UP ? AttachFace.FLOOR : face == Direction.DOWN ? AttachFace.CEILING : AttachFace.WALL;
                    var facing = face.getAxis().isHorizontal() ? face : Direction.NORTH;
                    for (var button : List.of(Blocks.JUNGLE_BUTTON, block("jungle_button"))) {
                        var mounted = button.defaultBlockState().setValue(ATTACH_FACE, hand).setValue(HORIZONTAL_FACING, facing);
                        full &= mounted.canSurvive(level, pos.relative(face));
                    }
                }
                for (var pickle : List.of(Blocks.SEA_PICKLE, block("sea_pickle"))) {
                    for (boolean wet : new boolean[] {false, true}) {
                        full &= pickle.defaultBlockState().setValue(WATERLOGGED, wet).canSurvive(level, pos.above());
                    }
                }
                if (!full) {
                    System.out.println("ARCANA_HUB16_CONTEXT_RETAINED " + label);
                    continue;
                }
                verifyPalette(test, codec, state);
                System.out.println("ARCANA_HUB16_CONTEXT_SUPPORT " + version + " " + label);
                supported++;
            }
        }
        test.assertTrue(supported > 0, "At least one real full-face support must be proven");
        test.succeed();
    }

    @GameTest
    public void extendedSpongeAbsorbsWaterAndStaysArcana(GameTestHelper test) {
        var water = SAMPLE.east();
        test.setBlock(water, Blocks.WATER);
        test.setBlock(SAMPLE, block("sponge"));
        test.assertBlockPresent(block("wet_sponge"), SAMPLE);
        test.assertTrue(test.getBlockState(water).getFluidState().isEmpty(), "The Arcana sponge really absorbs water");
        test.succeed();
    }

    @GameTest
    public void extendedObsidianActsAsCrystalBaseAndPortalMaterial(GameTestHelper test) {
        var obsidian = block("obsidian");
        var at = test.absolutePos(SAMPLE);
        test.setBlock(SAMPLE, obsidian);
        test.setBlock(SAMPLE.above(), Blocks.AIR);
        test.setBlock(SAMPLE.above(2), Blocks.AIR);
        test.assertTrue(test.getBlockState(SAMPLE).is(BlockTags.NETHER_PORTAL_FRAME), "Vanilla can assemble an Arcana portal frame");
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.END_CRYSTAL));
        var hit = new BlockHitResult(Vec3.atCenterOf(at).add(0, .5, 0), Direction.UP, at, false);
        var placed = player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        test.assertTrue(placed.consumesAction(), "A real end crystal can be placed on Arcana obsidian");
        test.succeed();
    }

    @GameTest
    public void furniturePaletteAndHeightmapUseRealBlocks(GameTestHelper test) throws IOException {
        var level = test.getLevel();
        var codec = PalettedContainerFactory.create(level.registryAccess()).blockStatesContainerCodec();
        var names = new java.util.ArrayList<>(List.of("decor/chair", "furniture/chair/up", "decor/small_table",
                "decor/small_table_cloth", "decor/large_table_end", "decor/large_table_middle", "decor/large_table_middle_leg"));
        for (String profile : List.of("45_no_bench", "45_no_bench_wooden_floor", "45_bench")) {
            names.add("decor/table/" + profile);
            for (String part : List.of("west", "north", "south", "east", "south_east")) {
                names.add("furniture/table/" + profile + "/" + part);
            }
            if (profile.equals("45_bench")) names.add("furniture/table/" + profile + "/south_west");
        }
        for (String path : names) {
            var block = BuiltInRegistries.BLOCK.getValue(Identifier.parse("arcana:" + path));
            test.assertTrue(block != Blocks.AIR && block != Blocks.BARRIER, "Expected registered furniture: " + path);
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var label = name(state);
                test.assertTrue(state.getFluidState().isEmpty(), label + " is dry");
                test.assertTrue(state.is(BlockTags.BLOCKS_MOTION), label + " counts as motion-blocking");
                for (var kind : List.of(Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR,
                        Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES)) {
                    test.assertTrue(kind.isOpaque().test(state), label + " contributes to " + kind);
                }
                verifyPalette(test, codec, state);
                verifyMixedFurniturePalette(test, codec, state);
                System.out.println("ARCANA_HUB16_FURNITURE_PALETTE " + label);
            }
        }
        test.succeed();
    }

    private static void verifyPalette(GameTestHelper test, Codec<PalettedContainer<BlockState>> codec, BlockState expected) {
        var state = new CompoundTag();
        state.putString("id", BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString());
        var props = new CompoundTag();
        expected.getValues().forEach(v -> props.putString(v.property().getName(), v.valueName()));
        if (!props.isEmpty()) state.put("properties", props);
        var list = new ListTag();
        list.add(state);
        var saved = new CompoundTag();
        saved.put("palette", list);
        var decoded = codec.parse(NbtOps.INSTANCE, saved).getOrThrow();
        var roundTrip = codec.parse(NbtOps.INSTANCE, codec.encodeStart(NbtOps.INSTANCE, decoded).getOrThrow()).getOrThrow();
        test.assertValueEqual(decoded.get(0, 0, 0), expected, name(expected) + " raw native palette");
        test.assertValueEqual(roundTrip.get(0, 0, 0), expected, name(expected) + " persisted native palette");
    }

    private static void verifyMixedFurniturePalette(GameTestHelper test, Codec<PalettedContainer<BlockState>> codec,
                                                    BlockState expected) throws IOException {
        var compound = new CompoundTag();
        compound.putString("id", BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString());
        var values = new CompoundTag();
        expected.getValues().forEach(v -> values.putString(v.property().getName(), v.valueName()));
        compound.put("properties", values);
        var palette = new ListTag();
        palette.add(compound);
        palette.add(StringTag.valueOf("minecraft:stone"));
        var data = new long[256];
        data[0] = 16; // Cell 1 uses the original second palette entry.
        var saved = new CompoundTag();
        saved.put("palette", palette);
        saved.putLongArray("data", data);
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            // The native wire format wraps the original scalar but leaves the new property compound intact.
            NbtIo.write(saved, out);
        }
        var readBack = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        var cells = codec.parse(NbtOps.INSTANCE, readBack).getOrThrow();
        test.assertValueEqual(cells.get(0, 0, 0), expected, name(expected) + " mixed native palette");
        test.assertValueEqual(cells.get(1, 0, 0), Blocks.STONE.defaultBlockState(), "Retained adjacent palette entry");
    }

    private static void sameShape(GameTestHelper test, VoxelShape a, VoxelShape b, String label) {
        test.assertFalse(Shapes.joinIsNotEmpty(a, b, BooleanOp.NOT_SAME), label);
    }

    private static TreeMap<String, String> properties(BlockState state) {
        var result = new TreeMap<String, String>();
        state.getValues().forEach(v -> result.put(v.property().getName(), v.valueName()));
        return result;
    }

    private static String name(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        var properties = properties(state);
        return properties.isEmpty() ? id : id + properties.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(",", "[", "]"));
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.parse("arcana:hub_extended/" + path));
    }
}
