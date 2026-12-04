package dev.mcharry.arcana.decor.material.fluid;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;

/** Exact 26.3 registries and palette codec, without starting a game or opening any world. */
public final class HubMaterialFluidsRegression {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        // Reproduce Fabric's mod registration window before freezing only this fixture JVM's registries.
        var bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        bootstrapped.setBoolean(null, true);
        FireBlock.bootStrap();
        DispenseItemBehavior.bootStrap();
        HubMaterialFluids.init();
        BuiltInRegistries.bootStrap();
        var water = (LiquidBlock) BuiltInRegistries.BLOCK.getValue(HubMaterialFluids.WATER_ID);
        // Fabric handles this for production registrations; the standalone registry has no mixins.
        water.getStateDefinition().getPossibleStates().forEach(BlockState::initCache);
        check(HubMaterialFluids.sources().equals(Map.of(HubMaterialFluids.WATER_ID, Blocks.WATER)), "only the native water source is mapped");
        check(water != Blocks.WATER && water.getStateDefinition().getPossibleStates().size() == 16, "distinct native block and all 16 levels");
        check(water.defaultBlockState().getValue(LiquidBlock.LEVEL) == 0, "native source level is default");
        testRawPalette(water);
        var registries = VanillaRegistries.createReloadableLookup(VanillaRegistries.createWorldLookup());
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(registries).forEach(DataComponentInitializers.PendingComponents::apply);
        testBucket(water);
        testCarrierPolicy(water);
        testBubbleColumn(water);
        testResources();
        System.out.println("Arcana water 26.3 fixture passed: 16 mixed native NBT palette round trips, exact native fluid and bucket identities, scoped flow decisions, native bubble occupancy and +20 block scheduling, five historical assets");
    }

    private static void testRawPalette(LiquidBlock water) throws Exception {
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, Blocks.AIR.defaultBlockState());
        var seen = new HashSet<BlockState>();
        for (int level = 0; level < 16; level++) {
            BlockState expected = state(water, level);
            BlockState vanilla = state(Blocks.WATER, level);
            check(seen.add(expected), "unique state at level " + level);
            check(BlockStateParser.serialize(expected).equals("arcana:hub_material/water[level=" + level + "]"), "serialized state at level " + level);
            check(expected.getFluidState() == vanilla.getFluidState(), "same native FluidState at level " + level);
            check(expected.getFluidState().getType() == (level == 0 ? Fluids.WATER : Fluids.FLOWING_WATER), "native registry identity at level " + level);
            check(expected.getFluidState().isSource() == (level == 0), "source at level " + level);
            check(expected.getFluidState().getValue(FlowingFluid.FALLING) == (level >= 8), "falling at level " + level);
            check(expected.getFluidState().createLegacyBlock().is(Blocks.WATER), "global native legacy block unaffected");
            var palette = new ListTag();
            palette.add(entry("arcana:hub_material/water", level));
            palette.add(entry("minecraft:water", level));
            palette.add(StringTag.valueOf("minecraft:stone"));
            var raw = new CompoundTag();
            raw.put("palette", palette);
            var packed = new long[256];
            packed[0] = 0x210; // Three adjacent cells use palette indexes 0, 1, 2 (4 bits each).
            raw.putLongArray("data", packed);
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                NbtIo.write(raw, out);
            }
            var readBack = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
            var translated = codec.parse(NbtOps.INSTANCE, readBack).getOrThrow();
            var roundTrip = codec.parse(NbtOps.INSTANCE, codec.encodeStart(NbtOps.INSTANCE, translated).getOrThrow()).getOrThrow();
            for (var cells : List.of(translated, roundTrip)) {
                check(cells.get(0, 0, 0) == expected, "raw and re-encoded Arcana level " + level);
                check(cells.get(1, 0, 0) == vanilla, "untouched adjacent vanilla level " + level);
                check(cells.get(2, 0, 0).is(Blocks.STONE), "untouched adjacent scalar entry");
            }
        }
    }

    private static CompoundTag entry(String id, int level) {
        var state = new CompoundTag();
        state.putString("id", id);
        var props = new CompoundTag();
        props.putString("level", Integer.toString(level));
        state.put("properties", props);
        return state;
    }

    private static void testBucket(LiquidBlock water) {
        BucketItem arcana = (BucketItem) BuiltInRegistries.ITEM.getValue(HubMaterialFluids.WATER_BUCKET_ID);
        check(HubMaterialFluids.items().equals(List.of(arcana)) && HubMaterialFluids.isWaterBucket(arcana), "registered bucket item");
        check(arcana.getContent() == Fluids.WATER && arcana.getContent().getBucket() == Items.WATER_BUCKET, "bucket content and untouched vanilla fluid-to-item mapping");
        check(DispenserBlock.DISPENSER_REGISTRY.get(arcana) != null && DispenserBlock.DISPENSER_REGISTRY.get(arcana)
                == DispenserBlock.DISPENSER_REGISTRY.get(Items.WATER_BUCKET), "native dispenser behavior");
        AtomicReference<BlockState> write = new AtomicReference<>();
        LevelAccessor subject = (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("setBlock")) throw new AssertionError("Unexpected level call " + method);
                    check(args[0].equals(BlockPos.ZERO) && (int) args[2] == 11, "native pickup position and flags");
                    write.set((BlockState) args[1]);
                    return true;
                });
        check(water.pickupBlock(null, subject, BlockPos.ZERO, state(water, 7)).isEmpty() && write.get() == null, "flowing water cannot be bucketed");
        check(water.pickupBlock(null, subject, BlockPos.ZERO, state(water, 15)).isEmpty() && write.get() == null, "falling water cannot be bucketed");
        var filled = water.pickupBlock(null, subject, BlockPos.ZERO, water.defaultBlockState());
        check(filled.is(arcana) && write.get().isAir(), "native source pickup yields the Arcana bucket and removes only the source");
        var vanilla = (LiquidBlock) Blocks.WATER;
        check(vanilla.pickupBlock(null, subject, BlockPos.ZERO, vanilla.defaultBlockState()).is(Items.WATER_BUCKET), "untouched vanilla pickup");
    }

    private static void testCarrierPolicy(LiquidBlock water) {
        var source = water.defaultBlockState();
        var vanilla = Blocks.WATER.defaultBlockState();
        var air = Blocks.AIR.defaultBlockState();
        var lava = Blocks.LAVA.defaultBlockState();
        var wet = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        var sideways = Fluids.WATER.getFlowing(7, false).createLegacyBlock();
        var falling = Fluids.WATER.getFlowing(8, true).createLegacyBlock();
        check(HubMaterialFluids.carryWater(vanilla) == source && HubMaterialFluids.carryWater(air) == air, "renewal and native drain choices");
        check(HubMaterialFluids.inheritCarrier(sideways, neighbor(source, BlockPos.ZERO.west()), BlockPos.ZERO, air, Direction.EAST)
                == state(water, 1), "free sideways flow inherits the donor");
        check(HubMaterialFluids.inheritCarrier(falling, neighbor(source, BlockPos.ZERO.above()), BlockPos.ZERO, air, Direction.DOWN)
                == state(water, 8), "falling flow inherits the donor");
        check(HubMaterialFluids.inheritCarrier(sideways, neighbor(source, BlockPos.ZERO.west()), BlockPos.ZERO, vanilla, Direction.EAST)
                == sideways, "existing vanilla water is not converted");
        check(HubMaterialFluids.inheritCarrier(sideways, neighbor(vanilla, BlockPos.ZERO.west()), BlockPos.ZERO, state(water, 3), Direction.EAST)
                == state(water, 1), "existing Arcana flow remains Arcana even when fed by vanilla water");
        check(wet.getFluidState().getType() == Fluids.WATER && !HubMaterialFluids.isWater(wet), "waterlogged block retains its own identity");
        check(HubMaterialFluids.inheritCarrier(sideways, neighbor(wet, BlockPos.ZERO.west()), BlockPos.ZERO, air, Direction.EAST)
                == sideways, "waterlogged donor does not mark the neighboring free-flow block");
        check(HubMaterialFluids.inheritCarrier(lava, neighbor(source, BlockPos.ZERO.above()), BlockPos.ZERO, air, Direction.DOWN)
                == lava, "native non-water write untouched");
    }

    private static void testBubbleColumn(LiquidBlock water) throws Exception {
        // The source-only JVM has no datapack loader. Bind the relevant vanilla tag members in memory.
        var bindTags = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        bindTags.setAccessible(true);
        bindTags.invoke(Fluids.WATER.builtInRegistryHolder(), List.of(FluidTags.BUBBLE_COLUMN_CAN_OCCUPY));
        bindTags.invoke(Blocks.SOUL_SAND.builtInRegistryHolder(), List.of(BlockTags.ENABLES_BUBBLE_COLUMN_PUSH_UP));
        var support = Blocks.SOUL_SAND.defaultBlockState();
        var origin = BlockPos.ZERO;
        var scheduled = new AtomicReference<List<Object>>();
        var tickAccess = (ScheduledTickAccess) Proxy.newProxyInstance(ScheduledTickAccess.class.getClassLoader(),
                new Class<?>[]{ScheduledTickAccess.class}, (proxy, method, args) -> {
                    check(method.getName().equals("scheduleTick") && scheduled.get() == null, "one native bubble block tick");
                    scheduled.set(List.of(args));
                    return null;
                });
        var schedule = LiquidBlock.class.getDeclaredMethod("tryScheduleBubbleBlockColumn", ScheduledTickAccess.class,
                BlockPos.class, BlockState.class);
        schedule.setAccessible(true);
        schedule.invoke(water, tickAccess, origin, Blocks.STONE.defaultBlockState());
        check(scheduled.get() == null, "ordinary support cannot schedule a column");
        schedule.invoke(water, tickAccess, origin, support);
        check(List.of(origin, water, 20).equals(scheduled.get()), "native +20 tick address is the Arcana block, not vanilla water");

        var cells = new HashMap<BlockPos, BlockState>();
        var level = (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockState" -> cells.getOrDefault((BlockPos) args[0], Blocks.AIR.defaultBlockState());
                    case "setBlock" -> {
                        check((int) args[2] == Block.UPDATE_CLIENTS, "native bubble column update flags");
                        cells.put(((BlockPos) args[0]).immutable(), (BlockState) args[1]);
                        yield true;
                    }
                    default -> throw new AssertionError("Unexpected bubble column level call " + method);
                });
        var expected = Blocks.BUBBLE_COLUMN.defaultBlockState().setValue(BubbleColumnBlock.DRAG_DOWN, false);
        for (Block first : List.of(water, Blocks.WATER)) {
            cells.clear();
            cells.put(origin, first.defaultBlockState());
            cells.put(origin.above(), (first == water ? Blocks.WATER : water).defaultBlockState());
            cells.put(origin.above(2), state(water, 8));
            BubbleColumnBlock.updateColumn(Blocks.BUBBLE_COLUMN, level, origin, support);
            check(cells.get(origin) == expected && cells.get(origin.above()) == expected,
                    "native column accepts both free source IDs in either order");
            check(cells.get(origin.above(2)) == state(water, 8), "native column stops at full falling water");
        }
        for (Block block : List.of(water, Blocks.WATER)) {
            for (int depth = 1; depth < 16; depth++) {
                BlockState flowing = state(block, depth);
                cells.put(origin, flowing);
                BubbleColumnBlock.updateColumn(Blocks.BUBBLE_COLUMN, level, origin, support);
                check(cells.get(origin) == flowing, "native column rejects non-source level " + depth);
            }
        }
        var slab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        cells.put(origin, slab);
        BubbleColumnBlock.updateColumn(Blocks.BUBBLE_COLUMN, level, origin, support);
        check(cells.get(origin) == slab, "native column rejects contained source water");
    }

    private static BlockGetter neighbor(BlockState state, BlockPos pos) {
        return (BlockGetter) Proxy.newProxyInstance(BlockGetter.class.getClassLoader(), new Class<?>[]{BlockGetter.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getBlockState")) throw new AssertionError("Unexpected fluid read " + method);
                    return args[0].equals(pos) ? state : Blocks.AIR.defaultBlockState();
                });
    }

    private static void testResources() throws Exception {
        try (var in = new InputStreamReader(Objects.requireNonNull(HubMaterialFluidsRegression.class
                .getResourceAsStream("/arcana/hub-material-fluids-map.json")), StandardCharsets.UTF_8)) {
            var map = JsonParser.parseReader(in).getAsJsonObject();
            check(map.size() == 1 && map.getAsJsonObject("sources").size() == 1 && map.getAsJsonObject("sources")
                    .get("minecraft:water").getAsString().equals("arcana:hub_material/water"), "exact scoped conversion map");
        }
        for (var item : Map.of("water_still.png", 0x8ee3fdc7L, "water_still.png.mcmeta", 0xb6a8c8bL,
                "water_flow.png", 0xd0077205L, "water_flow.png.mcmeta", 0x2c56bb8aL, "water_overlay.png", 0x84286f85L).entrySet()) {
            try (var stream = Objects.requireNonNull(HubMaterialFluidsRegression.class
                    .getResourceAsStream("/assets/arcana/textures/block/hub_material_fluid/" + item.getKey()), item.getKey())) {
                var crc = new CRC32();
                crc.update(stream.readAllBytes());
                check(crc.getValue() == item.getValue(), "designated ZIP bytes for " + item.getKey());
            }
        }
    }

    private static BlockState state(Block block, int level) {
        return block.defaultBlockState().setValue(LiquidBlock.LEVEL, level);
    }

    private static void check(boolean result, String description) {
        if (!result) throw new AssertionError(description);
    }
}
