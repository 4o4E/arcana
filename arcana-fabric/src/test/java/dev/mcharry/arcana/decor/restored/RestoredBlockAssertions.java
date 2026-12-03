package dev.mcharry.arcana.decor.restored;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.slf4j.LoggerFactory;

final class RestoredBlockAssertions {
    private static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger(RestoredBlockAssertions.class);
    static final BlockPos SAMPLE = new BlockPos(2, 2, 2);
    static final List<TagKey<Block>> MOTION_TAGS = List.of(BlockTags.BLOCKS_MOTION, BlockTags.BLOCKS_MOTION_NO_LEAVES,
            BlockTags.BLOCKS_MOTION_IN_HEIGHTMAP, BlockTags.BLOCKS_MOTION_IN_HEIGHTMAP_NO_LEAVES);

    private RestoredBlockAssertions() {}

    record Pair(String path, Block vanilla, Block restored) {}

    static Pair pair(GameTestHelper test, String path) {
        var vanillaId = Identifier.parse("minecraft:" + path);
        var restoredId = Identifier.parse("arcana:hub_restored/" + path);
        Block vanilla = BuiltInRegistries.BLOCK.getValue(vanillaId);
        Block restored = BuiltInRegistries.BLOCK.getValue(restoredId);
        test.assertTrue(vanilla != Blocks.AIR && restored != Blocks.AIR && vanilla != restored,
                "Expected distinct registered blocks " + vanillaId + " and " + restoredId);
        return new Pair(path, vanilla, restored);
    }

    static Map<String, String> properties(BlockState state) {
        return state.getValues().collect(Collectors.toMap(value -> value.property().getName(),
                value -> value.valueName(), (left, right) -> { throw new IllegalStateException("Duplicate property"); }, TreeMap::new));
    }

    static void sameTags(GameTestHelper test, Pair pair, List<TagKey<Block>> tags) {
        for (var tag : tags) {
            test.assertValueEqual(pair.restored().defaultBlockState().is(tag), pair.vanilla().defaultBlockState().is(tag),
                    pair.path() + " tag " + tag.location());
        }
    }

    static int compareStates(GameTestHelper test, Pair pair, int expectedCount) {
        var originalStates = pair.vanilla().getStateDefinition().getPossibleStates();
        var restoredStates = pair.restored().getStateDefinition().getPossibleStates();
        test.assertValueEqual(originalStates.size(), expectedCount, pair.path() + " vanilla state count");
        test.assertValueEqual(restoredStates.size(), expectedCount, pair.path() + " Arcana state count");
        var byProperties = restoredStates.stream().collect(Collectors.toMap(RestoredBlockAssertions::properties, Function.identity()));
        test.assertValueEqual(properties(pair.restored().defaultBlockState()), properties(pair.vanilla().defaultBlockState()),
                pair.path() + " default properties");
        String vanillaDefaultId = assertNameOnlyDecode(test, pair.vanilla().defaultBlockState());
        String restoredDefaultId = assertNameOnlyDecode(test, pair.restored().defaultBlockState());
        for (var vanilla : originalStates) {
            var key = properties(vanilla);
            var restored = byProperties.get(key);
            String label = pair.path() + key;
            test.assertTrue(restored != null, label + " missing Arcana state");
            comparePhysicalState(test, vanilla, restored, label);
            String vanillaNbt = verifyStateNbt(test, vanilla, key);
            String restoredNbt = verifyStateNbt(test, restored, key);
            LOGGER.info("ARCANA_RESTORED_STATE_PROOF {} {}", vanillaNbt, restoredNbt);
        }
        LOGGER.info("ARCANA_RESTORED_DEFAULT_PROOF {} {}", vanillaDefaultId, restoredDefaultId);
        return restoredStates.size();
    }

    private static void comparePhysicalState(GameTestHelper test, BlockState vanilla, BlockState restored, String label) {
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        sameShape(test, restored.getShape(level, pos), vanilla.getShape(level, pos), label + " outline");
        sameShape(test, restored.getCollisionShape(level, pos), vanilla.getCollisionShape(level, pos), label + " collision");
        sameShape(test, restored.getOcclusionShape(), vanilla.getOcclusionShape(), label + " occlusion");
        sameShape(test, restored.getBlockSupportShape(level, pos), vanilla.getBlockSupportShape(level, pos), label + " support");
        test.assertValueEqual(restored.getFluidState(), vanilla.getFluidState(), label + " fluid");
        test.assertValueEqual(restored.getLightEmission(), vanilla.getLightEmission(), label + " light emission");
        test.assertValueEqual(restored.getLightDampening(), vanilla.getLightDampening(), label + " light dampening");
        test.assertValueEqual(restored.propagatesSkylightDown(), vanilla.propagatesSkylightDown(), label + " skylight");
        test.assertValueEqual(restored.useShapeForLightOcclusion(), vanilla.useShapeForLightOcclusion(), label + " shape-based lighting");
        test.assertValueEqual(restored.isLightPermeable(), vanilla.isLightPermeable(), label + " light permeability");
        for (Direction side : Direction.values()) {
            sameShape(test, restored.getFaceOcclusionShape(side), vanilla.getFaceOcclusionShape(side), label + " light occlusion " + side);
        }
        for (var heightmap : Heightmap.Types.values()) {
            test.assertValueEqual(heightmap.isOpaque().test(restored), heightmap.isOpaque().test(vanilla), label + " heightmap " + heightmap);
        }
        test.assertValueEqual(restored.getDestroySpeed(level, pos), vanilla.getDestroySpeed(level, pos), label + " hardness");
        test.assertValueEqual(restored.requiresCorrectToolForDrops(), vanilla.requiresCorrectToolForDrops(), label + " needs tool");
    }

    private static void sameShape(GameTestHelper test, VoxelShape a, VoxelShape b, String label) {
        test.assertFalse(Shapes.joinIsNotEmpty(a, b, BooleanOp.NOT_SAME), label + " differs from vanilla");
    }

    private static String assertNameOnlyDecode(GameTestHelper test, BlockState expected) {
        var id = BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString();
        var tag = new CompoundTag();
        tag.putString(StateHolder.ID_TAG, id);
        test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow(), expected, id + " name-only default");
        return id;
    }

    private static String verifyStateNbt(GameTestHelper test, BlockState state, Map<String, String> properties) {
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
        test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), state, id + properties + " round trip");
        if (encoded instanceof net.minecraft.nbt.StringTag scalar) {
            test.assertValueEqual(scalar.value(), id, id + " encoded compact name");
            test.assertValueEqual(state, state.getBlock().defaultBlockState(), id + " compact encoding uses default state");
        } else if (encoded instanceof CompoundTag tag) {
            test.assertValueEqual(tag.getString(StateHolder.ID_TAG).orElseThrow(), id, id + " encoded name");
            var propertyTag = tag.getCompoundOrEmpty(StateHolder.PROPERTIES_TAG);
            for (String key : propertyTag.keySet()) {
                test.assertValueEqual(propertyTag.getString(key).orElseThrow(), properties.get(key), id + " encoded " + key);
            }
        } else {
            throw new IllegalStateException("Unexpected block state storage form: " + encoded);
        }
        if (properties.isEmpty()) return id;
        return id + properties.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(",", "[", "]"));
    }
}
