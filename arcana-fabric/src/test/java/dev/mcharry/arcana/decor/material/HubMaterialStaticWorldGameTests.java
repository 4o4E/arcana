package dev.mcharry.arcana.decor.material;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** A narrow runtime witness for inert construction materials, not an authorization to edit chunks. */
public final class HubMaterialStaticWorldGameTests {
    private static final List<String> SANDSTONE = List.of("sandstone", "smooth_sandstone", "cut_sandstone",
            "red_sandstone", "smooth_red_sandstone", "cut_red_sandstone", "chiseled_red_sandstone");

    @GameTest
    public void nativePlainConstructionStatesAndPalettes(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(new BlockPos(2, 2, 2));
        var codec = PalettedContainerFactory.create(level.registryAccess()).blockStatesContainerCodec();
        int pairs = 0;
        for (var entry : HubMaterialBlocks.sources().entrySet()) {
            Block vanilla = entry.getValue();
            Block arcana = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            String source = BuiltInRegistries.BLOCK.getKey(vanilla).toString();
            String path = BuiltInRegistries.BLOCK.getKey(vanilla).getPath();
            if (vanilla.getClass() != Block.class || arcana.getClass() != Block.class ||
                    !(path.endsWith("_concrete") || path.endsWith("_terracotta") || SANDSTONE.contains(path))) continue;
            var from = vanilla.defaultBlockState();
            var to = arcana.defaultBlockState();
            String target = entry.getKey().toString();
            test.assertTrue(arcana != vanilla && arcana.asItem() != vanilla.asItem(), "Distinct placeable material: " + source);
            test.assertValueEqual(vanilla.getStateDefinition().getPossibleStates().size(), 1, "Stateless source: " + source);
            test.assertValueEqual(arcana.getStateDefinition().getPossibleStates().size(), 1, "Stateless target: " + target);
            for (var state : List.of(from, to)) {
                test.assertTrue(!state.hasBlockEntity() && state.getFluidState().isEmpty() && !state.isSignalSource()
                        && !state.hasAnalogOutputSignal() && !state.isRandomlyTicking(), source + " has no dynamic behavior");
                test.assertFalse(Shapes.joinIsNotEmpty(state.getCollisionShape(level, pos), Shapes.block(), BooleanOp.NOT_SAME),
                        source + " has a full native collision shape");
                for (var face : Direction.values()) {
                    test.assertTrue(state.isFaceSturdy(level, pos, face, SupportType.FULL), source + " full support on " + face);
                }
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                var row = new CompoundTag();
                row.putString("id", id);
                var list = new ListTag();
                list.add(row);
                var tag = new CompoundTag();
                tag.put("palette", list);
                var first = codec.parse(NbtOps.INSTANCE, tag).getOrThrow();
                var saved = codec.encodeStart(NbtOps.INSTANCE, first).getOrThrow();
                test.assertValueEqual(codec.parse(NbtOps.INSTANCE, saved).getOrThrow().get(0, 0, 0), state, id + " native palette round-trip");
            }
            test.assertValueEqual(to.getDestroySpeed(level, pos), from.getDestroySpeed(level, pos), source + " hardness");
            test.assertValueEqual(to.requiresCorrectToolForDrops(), from.requiresCorrectToolForDrops(), source + " tool check");
            test.assertValueEqual(to.getLightDampening(), from.getLightDampening(), source + " light");
            test.assertValueEqual(to.getLightEmission(), from.getLightEmission(), source + " emission");
            for (var type : Heightmap.Types.values()) {
                test.assertValueEqual(type.isOpaque().test(to), type.isOpaque().test(from), source + " heightmap " + type);
            }
            System.out.println("ARCANA_HUB17_STATIC_NATIVE_PAIR " + source + " " + target);
            pairs++;
        }
        test.assertTrue(pairs > 0, "Expected at least one fully tested construction block");
        test.succeed();
    }
}
