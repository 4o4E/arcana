package dev.mcharry.arcana.decor.material.fluid;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.GrowingPlantHeadBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;

/** Live behavior fixtures intended only for a disposable, expressly authorized GameTest world. */
public final class HubMaterialWaterGameTests {
    private static final BlockPos P = new BlockPos(2, 2, 2);
    private static final String VANILLA = "minecraft:water";
    private static final String ARCANA = "arcana:hub_material/water";

    @GameTest
    public void nativeRegistryAndExactWaterPaletteWires(GameTestHelper test) throws IOException {
        var version = SharedConstants.getCurrentVersion();
        int dataVersion = version.dataVersion().version();
        test.assertTrue(version.name().equals("26.3") && dataVersion == 5023, "The proof is specific to Minecraft 26.3 / 5023");
        var source = Blocks.WATER;
        var target = water();
        test.assertTrue(source.getClass() == LiquidBlock.class && target instanceof LiquidBlock && target != source,
                "These must be distinct native liquid blocks");
        test.assertTrue(id(source).equals(VANILLA) && id(target).equals(ARCANA), "Exact registry water IDs");
        var flowingId = BuiltInRegistries.FLUID.getKey(Fluids.FLOWING_WATER).toString();
        var stillId = BuiltInRegistries.FLUID.getKey(Fluids.WATER).toString();
        test.assertTrue(flowingId.equals("minecraft:flowing_water") && stillId.equals(VANILLA), "Exact native fluid registry IDs");
        var fluids = new JsonArray();
        fluids.add(flowingId);
        fluids.add(stillId);
        var blocks = new JsonObject();
        blocks.add(id(source), registryBlock(test, source));
        blocks.add(id(target), registryBlock(test, target));
        var codec = PalettedContainerFactory.create(test.getLevel().registryAccess()).blockStatesContainerCodec();
        var pairs = new JsonObject();
        for (int level = 0; level < 16; level++) {
            var cells = codec.parse(NbtOps.INSTANCE, palette(id(source), id(target), Wire.EXPLICIT, level)).getOrThrow();
            var oldState = cells.get(0, 0, 0);
            var newState = cells.get(1, 0, 0);
            test.assertTrue(oldState == state(source, level) && newState == state(target, level),
                    "The explicit native palette preserves both IDs at level " + level);
            pairs.addProperty(BlockStateParser.serialize(oldState), BlockStateParser.serialize(newState));
        }
        var wires = new JsonArray();
        wires.add(Wire.EXPLICIT.id);
        for (Wire form : List.of(Wire.SCALAR, Wire.WRAPPED)) {
            var cells = codec.parse(NbtOps.INSTANCE, palette(id(source), id(target), form, 0)).getOrThrow();
            test.assertTrue(cells.get(0, 0, 0) == source.defaultBlockState() && cells.get(1, 0, 0) == target.defaultBlockState(),
                    "The native " + form.id + " wire preserves both default water IDs and level zero");
            if (form == Wire.WRAPPED) {
                test.assertTrue(cells.get(2, 0, 0) == Blocks.STONE.defaultBlockState(), "A mixed palette preserves its compound neighbor");
            }
            wires.add(form.id);
        }
        var registry = new JsonObject();
        registry.addProperty("minecraft", version.name());
        registry.addProperty("data_version", dataVersion);
        registry.add("blocks", blocks);
        registry.add("fluids", fluids);
        var wireProof = new JsonObject();
        wireProof.addProperty("data_version", dataVersion);
        wireProof.add("pairs", pairs);
        wireProof.add("wires", wires);
        System.out.println("ARCANA_HUB17_WATER_NATIVE_REGISTRY " + registry);
        System.out.println("ARCANA_HUB17_WATER_NATIVE_WIRES " + wireProof);
        test.succeed();
    }

    @GameTest(maxTicks = 30)
    public void scheduledNativeWaterTickActuallyFlowsSideways(GameTestHelper test) {
        var next = P.east();
        for (var cell : List.of(P, next)) {
            test.setBlock(cell.below(), Blocks.STONE);
            test.setBlock(cell.north(), Blocks.STONE);
            test.setBlock(cell.south(), Blocks.STONE);
        }
        test.setBlock(P.west(), Blocks.STONE);
        test.setBlock(next.east(), Blocks.STONE);
        test.assertBlockPresent(Blocks.AIR, next);
        var scheduled = test.getLevel().getFluidTicks();
        var sourcePos = test.absolutePos(P);
        var nextPos = test.absolutePos(next);
        test.setBlock(P, water());
        test.assertTrue(scheduled.hasScheduledTick(sourcePos, Fluids.WATER)
                && !scheduled.hasScheduledTick(sourcePos, Fluids.FLOWING_WATER), "Placement queues a native still-water tick");
        test.assertBlockPresent(Blocks.AIR, next);
        // Do not manually invoke FluidState.tick: the pending source tick must fill the channel.
        test.succeedWhen(() -> {
            test.assertBlockState(P, state(water(), 0));
            test.assertBlockState(next, state(water(), 1));
            var resulting = test.getBlockState(next).getFluidState();
            test.assertTrue(resulting.getType() == Fluids.FLOWING_WATER && !resulting.getValue(FlowingFluid.FALLING),
                    "Side flow is native non-falling flowing water");
            test.assertTrue(scheduled.hasScheduledTick(nextPos, Fluids.FLOWING_WATER)
                    && !scheduled.hasScheduledTick(nextPos, Fluids.WATER), "Side flow queues a native flowing-water follow-up tick");
            passed("side_flow");
            passed("scheduled_native_fluid_ticks");
        });
    }

    @GameTest
    public void waterFlowsDownAndRenewsWithoutConvertingVanilla(GameTestHelper test) {
        test.setBlock(P.above(), water());
        tick(test, P.above());
        test.assertBlockState(P, state(water(), 8));
        test.assertTrue(test.getBlockState(P).getFluidState().getValue(FlowingFluid.FALLING), "The descending Arcana block carries native falling water");
        passed("downward_flow");
        test.setBlock(P.above(), Blocks.AIR);
        test.setBlock(P.below(), Blocks.STONE);
        test.setBlock(P.north(), Blocks.STONE);
        test.setBlock(P.south(), Blocks.STONE);
        test.setBlock(P.west(), Blocks.WATER);
        test.setBlock(P.east(), water());
        test.setBlock(P, state(water(), 6));
        tick(test, P);
        test.assertBlockState(P, state(water(), 0));
        passed("renewal");
        test.setBlock(P, state(Blocks.WATER, 6));
        tick(test, P);
        test.assertBlockState(P, state(Blocks.WATER, 0));
        test.assertBlockState(P.west(), state(Blocks.WATER, 0));
        test.assertBlockState(P.east(), state(water(), 0));
        passed("mixed_vanilla");
        test.setBlock(P.west(), Blocks.STONE);
        test.setBlock(P.east(), Blocks.STONE);
        test.setBlock(P, state(water(), 6));
        tick(test, P);
        test.assertBlockPresent(Blocks.AIR, P);
        passed("drainage");
        test.succeed();
    }

    @GameTest
    public void bucketRoundTripAndEdgeWaterlogging(GameTestHelper test) {
        var level = test.getLevel();
        var arcana = (BucketItem) BuiltInRegistries.ITEM.getValue(HubMaterialFluids.WATER_BUCKET_ID);
        var vanilla = (BucketItem) Items.WATER_BUCKET;
        var pos = test.absolutePos(P);
        test.assertTrue(arcana.getContent() == Fluids.WATER, "The Arcana bucket operates on native water");
        test.assertTrue(arcana.emptyContents(null, level, pos, null), "The Arcana bucket empties into free space");
        test.assertBlockState(P, state(water(), 0));
        test.assertTrue(vanilla.emptyContents(null, level, pos, null), "A vanilla bucket accepts an existing Arcana source");
        test.assertBlockState(P, state(water(), 0));
        test.assertTrue(((LiquidBlock) water()).pickupBlock(null, level, pos, test.getBlockState(P)).is(arcana), "Pickup returns the same Arcana bucket");
        test.assertBlockPresent(Blocks.AIR, P);
        test.assertTrue(vanilla.emptyContents(null, level, pos, null), "Vanilla bucket still empties normally");
        test.assertBlockState(P, state(Blocks.WATER, 0));
        passed("bucket_round_trip");
        test.setBlock(P.east(), Blocks.OAK_SLAB);
        test.assertTrue(arcana.emptyContents(null, level, test.absolutePos(P.east()), null), "Arcana bucket can waterlog a native slab");
        test.assertBlockPresent(Blocks.OAK_SLAB, P.east());
        test.assertBlockProperty(P.east(), BlockStateProperties.WATERLOGGED, true);
        test.assertTrue(test.getBlockState(P.east()).getFluidState().getType() == Fluids.WATER, "The edge slab has native water, not a carrier block");
        passed("waterlogged_edge");
        test.succeed();
    }

    @GameTest
    public void spongeAbsorbsBothIdentitiesAndLavaSolidifies(GameTestHelper test) {
        test.setBlock(P.west(), water());
        test.setBlock(P.east(), state(Blocks.WATER, 1));
        test.setBlock(P, Blocks.SPONGE);
        test.assertBlockPresent(Blocks.WET_SPONGE, P);
        test.assertBlockPresent(Blocks.AIR, P.west());
        test.assertBlockPresent(Blocks.AIR, P.east());
        passed("sponge");
        test.setBlock(P, water());
        test.setBlock(P.east(), Blocks.LAVA);
        test.assertBlockPresent(Blocks.OBSIDIAN, P.east());
        test.setBlock(P.east(), state(Blocks.LAVA, 1));
        test.assertBlockPresent(Blocks.COBBLESTONE, P.east());
        test.assertBlockPresent(water(), P);
        passed("lava");
        test.succeed();
    }

    @GameTest(maxTicks = 40)
    public void bubbleColumnOccupiesMixedSourcesButNotFlowingWater(GameTestHelper test) {
        var level = test.getLevel();
        var arcanaWater = water();
        test.setBlock(P.below(), Blocks.SOUL_SAND);
        test.setBlock(P, arcanaWater);
        test.setBlock(P.above(), Blocks.WATER);
        test.assertTrue(level.getBlockTicks().hasScheduledTick(test.absolutePos(P), arcanaWater),
                "Native bubble creation schedules the actual Arcana source block");
        // In 26.3 LiquidBlock schedules its bubble-column block tick at +20, not its +5 fluid tick.
        test.runAtTickTime(25, () -> {
            test.assertBlockPresent(Blocks.BUBBLE_COLUMN, P);
            test.assertBlockPresent(Blocks.BUBBLE_COLUMN, P.above());
            test.assertBlockProperty(P, BubbleColumnBlock.DRAG_DOWN, false);
            // Probe the native occupancy rule directly, before a separate fluid tick can renew these cells.
            var edge = P.east();
            var support = Blocks.SOUL_SAND.defaultBlockState();
            test.setBlock(edge.below(), support);
            for (var excluded : new BlockState[]{state(arcanaWater, 2), state(arcanaWater, 8),
                    Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true)}) {
                test.setBlock(edge, excluded);
                BubbleColumnBlock.updateColumn(Blocks.BUBBLE_COLUMN, level, test.absolutePos(edge), support);
                test.assertBlockState(edge, excluded);
            }
            passed("bubble_column");
            test.succeed();
        });
    }

    @GameTest
    public void kelpCanGrowIntoPureArcanaWater(GameTestHelper test) {
        test.setBlock(P.below(), Blocks.STONE);
        var kelp = (KelpBlock) Blocks.KELP;
        var planted = kelp.defaultBlockState().setValue(GrowingPlantHeadBlock.AGE, 1);
        test.setBlock(P, planted);
        test.setBlock(P.above(), water());
        var level = test.getLevel();
        var pos = test.absolutePos(P);
        test.assertTrue(kelp.isValidBonemealTarget(level, pos, planted, BonemealSource.INTERACTION), "Kelp's native growth check accepts Arcana free water");
        kelp.performBonemeal(level, level.getRandom(), pos, planted, BonemealSource.INTERACTION);
        test.assertBlockPresent(Blocks.KELP, P.above());
        test.assertTrue(test.getBlockState(P.above()).getFluidState().getType() == Fluids.WATER, "Kelp retains native contained water");
        passed("kelp");
        test.succeed();
    }

    private static void passed(String check) {
        System.out.println("ARCANA_HUB17_WATER_CHECK_OK " + check);
    }

    private static String id(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    private static JsonObject registryBlock(GameTestHelper test, Block block) {
        var domain = block.getStateDefinition();
        test.assertTrue(domain.getProperties().size() == 1 && domain.getProperty("level") == LiquidBlock.LEVEL
                && domain.getPossibleStates().size() == 16, "The water registry has exactly 16 level-only states");
        test.assertTrue(block.defaultBlockState() == state(block, 0), "The default water state is level zero");
        var states = new JsonArray();
        boolean hasBlockEntity = false;
        for (int level = 0; level < 16; level++) {
            var value = state(block, level);
            var fluid = value.getFluidState();
            test.assertTrue(domain.getPossibleStates().contains(value) && value.getBlock() == block,
                    "The exact block owns water level " + level);
            test.assertTrue(fluid.getType() == (level == 0 ? Fluids.WATER : Fluids.FLOWING_WATER),
                    "Water level " + level + " uses the native fluid registry identity");
            if (level != 0) {
                test.assertTrue(fluid.getValue(FlowingFluid.FALLING) == (level >= 8), "Native falling flag at water level " + level);
            }
            hasBlockEntity |= value.hasBlockEntity();
            states.add(BlockStateParser.serialize(value));
        }
        test.assertFalse(hasBlockEntity, "The native water states cannot own block entities");
        var result = new JsonObject();
        result.addProperty("default_state", BlockStateParser.serialize(block.defaultBlockState()));
        result.add("states", states);
        result.addProperty("native_liquid_block", block instanceof LiquidBlock);
        result.addProperty("has_block_entity", hasBlockEntity);
        return result;
    }

    private enum Wire {
        EXPLICIT("explicit_5023_all_levels"), SCALAR("scalar_5023_level_zero"), WRAPPED("wrapped_scalar_5023_level_zero");

        private final String id;

        Wire(String id) {
            this.id = id;
        }
    }

    private static CompoundTag palette(String source, String target, Wire wire, int level) throws IOException {
        // Write the physical tag types, then make Mojang's NBT reader interpret them.
        // Constructing a ListTag directly would miss the wrapped string's wire-level unwrapping.
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(9);
            out.writeUTF("palette");
            out.writeByte(wire == Wire.SCALAR ? 8 : 10);
            out.writeInt(wire == Wire.WRAPPED ? 3 : 2);
            for (String id : List.of(source, target)) {
                if (wire == Wire.SCALAR) {
                    out.writeUTF(id);
                } else if (wire == Wire.WRAPPED) {
                    writeString(out, "", id);
                    out.writeByte(0);
                } else {
                    writeString(out, "id", id);
                    out.writeByte(10);
                    out.writeUTF("properties");
                    writeString(out, "level", Integer.toString(level));
                    out.writeByte(0);
                    out.writeByte(0);
                }
            }
            if (wire == Wire.WRAPPED) {
                writeString(out, "id", "minecraft:stone");
                out.writeByte(0);
            }
            out.writeByte(12);
            out.writeUTF("data");
            out.writeInt(256);
            // 4096 cells at 4 padded bits; cells x=1 and x=2 select entries 1 and 2.
            out.writeLong(wire == Wire.WRAPPED ? 0x210 : 0x10);
            for (int index = 1; index < 256; index++) out.writeLong(0L);
            out.writeByte(0);
        }
        return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private static void writeString(DataOutputStream out, String key, String value) throws IOException {
        out.writeByte(8);
        out.writeUTF(key);
        out.writeUTF(value);
    }

    private static Block water() {
        return BuiltInRegistries.BLOCK.getValue(HubMaterialFluids.WATER_ID);
    }

    private static BlockState state(Block block, int level) {
        return block.defaultBlockState().setValue(LiquidBlock.LEVEL, level);
    }

    private static void tick(GameTestHelper test, BlockPos relative) {
        var block = test.getBlockState(relative);
        block.getFluidState().tick(test.getLevel(), test.absolutePos(relative), block);
    }
}
