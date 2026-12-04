package dev.mcharry.arcana.decor.material;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.placement.VegetationPlacements;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingParticlesLeavesBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TallGrassBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.grower.TreeGrower;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.predicates.LootPredicates;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Standalone 26.3 registry/neighborhood regression. Does not start Minecraft or open a world. */
public final class HubMaterialBlocksRegression {
    private static final BlockPos POS = BlockPos.ZERO;
    private static final RandomSource RANDOM = RandomSource.create(194L);
    private static final List<Object> TICKS = new ArrayList<>();
    private static final ScheduledTickAccess TICK_ACCESS = (ScheduledTickAccess) Proxy.newProxyInstance(
        HubMaterialBlocksRegression.class.getClassLoader(), new Class<?>[]{ScheduledTickAccess.class}, (proxy, method, args) -> {
            if (method.getName().equals("scheduleTick")) {
                require(args[0].equals(POS), "native tick position");
                TICKS.add(args[1]);
                return null;
            }
            throw new AssertionError("Unexpected tick access: " + method);
        });

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        // The real Fabric registration point precedes registry freeze. Fake just that lifecycle flag.
        var bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        bootstrapped.setBoolean(null, true);
        FireBlock.bootStrap();
        require(Items.AIR != null, "vanilla items initialized before material registration");
        var registerExtended = HubExtendedBlocks.class.getDeclaredMethod("register", Consumer.class);
        registerExtended.setAccessible(true);
        registerExtended.invoke(null, (Consumer<Block>) ignored -> {});
        Map<Block, Block> firePairs = new HashMap<>();
        HubMaterialBlocks.register((source, target) -> firePairs.put(target, source));
        BuiltInRegistries.bootStrap();
        bindFixtureTags();
        for (var item : HubMaterialBlocks.items()) {
            item.getBlock().getStateDefinition().getPossibleStates().forEach(BlockState::initCache);
        }
        var count = verifyRegistration(firePairs);
        verifyNativeConnections();
        verifyFallAndHardening();
        verifyPlantAndDoorStates();
        verifyFoliageAndSapling();
        verifyBonemealOffspring();
        verifyScopedTransitions();
        verifyComponentDefaults();
        System.out.println("Hub materials 26.3 regression passed: " + HubMaterialBlocks.sources().size() + " IDs; " + count
            + " full states; mixed joins, double plants/doors, falling and powder hardening, foliage and acacia growth, scoped transitions, item defaults");
    }

    private static int verifyRegistration(Map<Block, Block> firePairs) throws Exception {
        require(HubMaterialBlocks.sources().size() == HubMaterialBlocks.items().size(), "one BlockItem per block");
        JsonObject declarations = sources("hub-material-blocks-map.json");
        require(HubMaterialBlocks.sources().size() == declarations.size(), "one registry entry per map source");
        for (String family : List.of("hub-extended-map.json", "hub-restored-map.json")) {
            var existing = sources(family);
            require(declarations.keySet().stream().noneMatch(existing::has), "do not shadow a native restored source: " + family);
        }
        require(firePairs.size() == declarations.size(), "every target passed to vanilla flammability copier");
        int total = 0;
        for (var entry : declarations.entrySet()) {
            Identifier from = Identifier.parse(entry.getKey());
            Identifier to = Identifier.parse(entry.getValue().getAsString());
            Block source = BuiltInRegistries.BLOCK.getValue(from);
            Block target = BuiltInRegistries.BLOCK.getValue(to);
            require(to.equals(targetId(from.getPath())), "scope " + to);
            require(target != source && source == HubMaterialBlocks.sources().get(to) && source == firePairs.get(target), "registry/source map " + to);
            require(target.asItem() != source.asItem() && target.asItem().getClass() == source.asItem().getClass()
                && target.asItem() == BuiltInRegistries.ITEM.getValue(to) && HubMaterialBlocks.items().contains(target.asItem()), "native item " + to);
            require(target.getClass() == source.getClass(), "exact native implementation " + to);
            require(target.getExplosionResistance() == source.getExplosionResistance(), "explosion resistance " + to);
            require(target.getLootTable().orElseThrow().identifier().equals(to.withPrefix("blocks/")), "isolated vanilla-derived loot " + to);
            require(suffix(target.defaultBlockState()).equals(suffix(source.defaultBlockState())), "default state " + to);
            var normalStates = source.getStateDefinition().getPossibleStates().stream()
                .collect(Collectors.toMap(HubMaterialBlocksRegression::suffix, state -> state));
            var actualStates = target.getStateDefinition().getPossibleStates();
            require(actualStates.size() == normalStates.size(), "state domain " + to);
            for (BlockState state : actualStates) {
                BlockState original = normalStates.get(suffix(state));
                require(original != null && !state.hasBlockEntity(), "state/property parity " + state);
                require(state.getFluidState() == original.getFluidState(), "native fluid state " + state);
                require(state.getPistonPushReaction() == original.getPistonPushReaction(), "piston " + state);
                require(state.isRandomlyTicking() == original.isRandomlyTicking(), "random ticks " + state);
                require(state.getSoundType() == original.getSoundType() && state.ignitedByLava() == original.ignitedByLava(), "sound and ignition " + state);
                require(state.getLightEmission() == original.getLightEmission() && state.getMapColor(EmptyBlockGetter.INSTANCE, POS)
                    == original.getMapColor(EmptyBlockGetter.INSTANCE, POS), "light and map color " + state);
                require(state.requiresCorrectToolForDrops() == original.requiresCorrectToolForDrops()
                    && state.getDestroySpeed(EmptyBlockGetter.INSTANCE, POS) == original.getDestroySpeed(EmptyBlockGetter.INSTANCE, POS), "harvest " + state);
                require(state.getCollisionShape(EmptyBlockGetter.INSTANCE, POS).toAabbs().equals(
                    original.getCollisionShape(EmptyBlockGetter.INSTANCE, POS).toAabbs()), "collision " + state);
                require(state.getShape(EmptyBlockGetter.INSTANCE, POS).toAabbs().equals(
                    original.getShape(EmptyBlockGetter.INSTANCE, POS).toAabbs()), "outline " + state);
                for (Rotation rotation : Rotation.values()) require(suffix(state.rotate(rotation)).equals(suffix(original.rotate(rotation))), "rotation " + state);
                for (Mirror mirror : Mirror.values()) require(suffix(state.mirror(mirror)).equals(suffix(original.mirror(mirror))), "mirror " + state);
            }
            if (target instanceof FlowerBlock flower) {
                require(flower.getSuspiciousEffects().equals(((FlowerBlock) source).getSuspiciousEffects()), "vanilla suspicious stew " + to);
            } else if (target instanceof DoorBlock door) {
                require(door.type() == ((DoorBlock) source).type(), "vanilla door sound/manual/redstone policy " + to);
            } else if (target instanceof StainedGlassBlock glass) {
                require(glass.getColor() == ((StainedGlassBlock) source).getColor(), "beacon beam " + to);
            } else if (target instanceof StainedGlassPaneBlock glass) {
                require(glass.getColor() == ((StainedGlassPaneBlock) source).getColor(), "pane beacon beam " + to);
            } else if (target instanceof FenceGateBlock) {
                var gateType = FenceGateBlock.class.getDeclaredField("type");
                gateType.setAccessible(true);
                require(gateType.get(target) == gateType.get(source), "gate sounds " + to);
            }
            total += actualStates.size();
        }
        require(total > 2500 && declarations.has("minecraft:grass_block") && declarations.has("minecraft:dirt")
            && declarations.has("minecraft:sand") && declarations.has("minecraft:cyan_concrete"), "major families are present");
        return total;
    }

    private static void bindFixtureTags() {
        var blocks = (MappedRegistry<Block>) BuiltInRegistries.BLOCK;
        Map<TagKey<Block>, List<Holder<Block>>> tags = new HashMap<>();
        tags.put(BlockTags.FENCES, holders(blocks, Blocks.OAK_FENCE, Blocks.NETHER_BRICK_FENCE, variant("birch_fence"), variant("nether_brick_fence")));
        tags.put(BlockTags.WOODEN_FENCES, holders(blocks, Blocks.OAK_FENCE, variant("birch_fence")));
        tags.put(BlockTags.WALLS, holders(blocks, Blocks.COBBLESTONE_WALL, variant("mossy_cobblestone_wall")));
        tags.put(BlockTags.PREVENTS_NEARBY_LEAF_DECAY, holders(blocks, Blocks.OAK_LOG, variant("acacia_log")));
        tags.put(BlockTags.SNOW, holders(blocks, Blocks.SNOW, Blocks.SNOW_BLOCK, variant("snow_block")));
        tags.put(BlockTags.DIRT, holders(blocks, Blocks.DIRT, variant("dirt"), variant("coarse_dirt")));
        tags.put(BlockTags.GRASS_BLOCKS, holders(blocks, Blocks.GRASS_BLOCK, variant("grass_block")));
        tags.put(BlockTags.SUPPORTS_VEGETATION, holders(blocks, Blocks.DIRT, Blocks.GRASS_BLOCK,
            variant("dirt"), variant("coarse_dirt"), variant("grass_block")));
        blocks.prepareTagReload(new TagLoader.LoadResult<>(Registries.BLOCK, tags)).apply();
        var fluids = (MappedRegistry<Fluid>) BuiltInRegistries.FLUID;
        fluids.prepareTagReload(new TagLoader.LoadResult<>(Registries.FLUID,
            Map.of(FluidTags.WATER, holders(fluids, Fluids.WATER, Fluids.FLOWING_WATER)))).apply();
    }

    @SafeVarargs
    private static <T> List<Holder<T>> holders(MappedRegistry<T> registry, T... values) {
        List<Holder<T>> list = new ArrayList<>();
        for (T value : values) list.add(registry.wrapAsHolder(value));
        return list;
    }

    private static void verifyNativeConnections() throws Exception {
        var pane = (IronBarsBlock) variant("cyan_stained_glass_pane");
        require(pane.attachsTo(Blocks.IRON_BARS.defaultBlockState(), false), "restored pane connects to vanilla iron bars");
        require(((IronBarsBlock) Blocks.GLASS_PANE).attachsTo(pane.defaultBlockState(), false), "vanilla pane connects to restored pane");
        require(pane.attachsTo(variant("mossy_cobblestone_wall").defaultBlockState(), false), "pane/wall connection");
        require(!pane.attachsTo(Blocks.AIR.defaultBlockState(), false), "pane doesn't invent arm toward air");
        var fence = (FenceBlock) variant("birch_fence");
        require(fence.connectsTo(Blocks.OAK_FENCE.defaultBlockState(), false, Direction.NORTH), "mixed wooden fences");
        require(((FenceBlock) Blocks.OAK_FENCE).connectsTo(fence.defaultBlockState(), false, Direction.NORTH), "mixed fence reverse");
        require(!fence.connectsTo(Blocks.NETHER_BRICK_FENCE.defaultBlockState(), false, Direction.NORTH), "wood/nether separation");
        var nether = (FenceBlock) variant("nether_brick_fence");
        require(nether.connectsTo(Blocks.NETHER_BRICK_FENCE.defaultBlockState(), false, Direction.NORTH), "mixed nether fence");
        var gate = variant("oak_fence_gate").defaultBlockState().setValue(FenceGateBlock.FACING, Direction.NORTH);
        require(fence.connectsTo(gate, false, Direction.EAST) && !fence.connectsTo(gate, false, Direction.NORTH), "gate axis affects connection");
        var mixed = (WallBlock) variant("mossy_cobblestone_wall");
        var joined = edge(mixed.defaultBlockState().setValue(WallBlock.WATERLOGGED, true), Direction.NORTH,
            Blocks.COBBLESTONE_WALL.defaultBlockState(), Map.of());
        require(joined.getValue(WallBlock.NORTH) != WallSide.NONE && joined.getFluidState().isSource(), "mixed wall is connected and waterlogged");
        require(TICKS.remove(Fluids.WATER), "wall neighbor update schedules a fluid tick");
        var infer = StairBlock.class.getDeclaredMethod("getStairsShape", BlockState.class, BlockGetter.class, BlockPos.class);
        infer.setAccessible(true);
        var pair = List.of(variant("oak_stairs"), Blocks.SANDSTONE_STAIRS);
        for (int i = 0; i < 2; i++) {
            var center = pair.get(i).defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.TOP).setValue(StairBlock.WATERLOGGED, true);
            var neighbor = pair.get(1 - i).defaultBlockState().setValue(StairBlock.FACING, Direction.WEST).setValue(StairBlock.HALF, Half.TOP);
            require(infer.invoke(null, center, level(Map.of(POS.north(), neighbor)), POS) == StairsShape.OUTER_LEFT, "native mixed stair corner");
        }
        var slab = (SlabBlock) variant("sandstone_slab");
        BlockState half = slab.defaultBlockState();
        require(slab.canPlaceLiquid(null, EmptyBlockGetter.INSTANCE, POS, half, Fluids.WATER)
            && !slab.canPlaceLiquid(null, EmptyBlockGetter.INSTANCE, POS, half.setValue(SlabBlock.TYPE, SlabType.DOUBLE), Fluids.WATER), "only single slabs accept water");
    }

    private static void verifyFallAndHardening() {
        TICKS.clear();
        for (String path : List.of("sand", "red_sand", "gravel")) {
            var block = (ColoredFallingBlock) variant(path);
            var normal = (ColoredFallingBlock) BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(path));
            require(block.getDustColor(block.defaultBlockState(), EmptyBlockGetter.INSTANCE, POS)
                == normal.getDustColor(normal.defaultBlockState(), EmptyBlockGetter.INSTANCE, POS), "native falling dust " + path);
            edge(block.defaultBlockState(), Direction.DOWN, Blocks.AIR.defaultBlockState(), Map.of());
            require(TICKS.remove(block), "native falling tick schedules itself " + path);
        }
        for (String path : List.of("black", "blue", "brown", "cyan", "gray", "green", "light_blue", "light_gray", "lime", "magenta", "orange",
            "pink", "purple", "red", "white", "yellow")) {
            String concrete = path + "_concrete";
            var powder = variant(concrete + "_powder").defaultBlockState();
            var wet = edge(powder, Direction.EAST, Blocks.WATER.defaultBlockState(), Map.of());
            var target = path.equals("red") || path.equals("lime") ? BuiltInRegistries.BLOCK.getValue(
                Identifier.fromNamespaceAndPath("arcana", "hub_extended/" + concrete)) : variant(concrete);
            require(wet.getBlock() == target, "water hardens to historical concrete " + path);
            require(edge(powder, Direction.EAST, Blocks.LAVA.defaultBlockState(), Map.of()) == powder
                && TICKS.remove(powder.getBlock()), "lava does not harden and fall is still scheduled " + path);
        }
    }

    private static void verifyPlantAndDoorStates() {
        var grass = (GrassBlock) variant("grass_block");
        var wetSnow = edge(grass.defaultBlockState(), Direction.UP, variant("snow_block").defaultBlockState(), Map.of());
        require(wetSnow.getValue(SnowyBlock.SNOWY), "native snow tag sets snowy grass");
        require(!edge(wetSnow, Direction.UP, Blocks.AIR.defaultBlockState(), Map.of()).getValue(SnowyBlock.SNOWY), "uncovering grass clears snowy state");
        var fern = (TallGrassBlock) variant("fern");
        var soil = level(Map.of(POS.below(), variant("dirt").defaultBlockState()));
        require(fern.defaultBlockState().canSurvive(soil, POS), "variant fern on variant dirt");
        require(Blocks.DANDELION.defaultBlockState().canSurvive(soil, POS), "vanilla flowers on variant dirt");
        require(!fern.defaultBlockState().canSurvive(level(Map.of()), POS), "fern cannot float");
        require(grass.isValidBonemealTarget(level(Map.of()), POS, grass.defaultBlockState(), BonemealSource.values()[0]), "grass accepts bonemeal with room above");
        var plant = variant("large_fern").defaultBlockState();
        var top = plant.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER);
        var plantSoil = Map.of(POS.below(), variant("dirt").defaultBlockState());
        require(edge(plant, Direction.UP, top, plantSoil) == plant, "two compatible plant halves survive");
        require(edge(plant, Direction.UP, Blocks.LARGE_FERN.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER),
            plantSoil).isAir(), "unpaired/mixed plant halves follow vanilla broken-plant behavior");
        var door = variant("spruce_door").defaultBlockState();
        var upper = door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER).setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT)
            .setValue(DoorBlock.POWERED, true).setValue(DoorBlock.OPEN, true).setValue(DoorBlock.FACING, Direction.WEST);
        var synced = edge(door, Direction.UP, upper, Map.of());
        require(synced.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER && synced.getValue(DoorBlock.HINGE) == DoorHingeSide.RIGHT
            && synced.getValue(DoorBlock.POWERED) && synced.getValue(DoorBlock.OPEN) && synced.getValue(DoorBlock.FACING) == Direction.WEST,
            "native door synchronizes halves, hinge, facing, power and open state");
        require(edge(door, Direction.UP, Blocks.AIR.defaultBlockState(), Map.of()).isAir(), "orphan door half is removed");
    }

    private static void verifyFoliageAndSapling() throws Exception {
        var distance = LeavesBlock.class.getDeclaredMethod("updateDistance", BlockState.class, LevelAccessor.class, BlockPos.class);
        distance.setAccessible(true);
        var chance = FallingParticlesLeavesBlock.class.getDeclaredField("leafParticleChance");
        chance.setAccessible(true);
        var ambience = LeavesBlock.class.getDeclaredField("ambientLeavesBlockSoundPlayer");
        ambience.setAccessible(true);
        var originalLeaf = Blocks.OAK_LEAVES.defaultBlockState();
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak")) {
            Block leaf = variant(wood + "_leaves");
            Block source = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(wood + "_leaves"));
            require(ambience.get(leaf).equals(ambience.get(source)), "native leaf ambience " + wood);
            if (source instanceof FallingParticlesLeavesBlock) {
                require(chance.getFloat(source) == chance.getFloat(leaf), "native leaf particle chance " + wood);
            }
            var detached = leaf.defaultBlockState();
            require(detached.getValue(LeavesBlock.DISTANCE) == 7 && detached.isRandomlyTicking(), "unsupported leaves decay " + wood);
            require(!detached.setValue(LeavesBlock.PERSISTENT, true).isRandomlyTicking(), "persistent leaves do not decay " + wood);
            var supported = (BlockState) distance.invoke(null, detached, level(Map.of(POS.north(), Blocks.OAK_LOG.defaultBlockState())), POS);
            require(supported.getValue(LeavesBlock.DISTANCE) == 1 && !supported.isRandomlyTicking(), "variant leaves kept by vanilla logs " + wood);
            var nativeOnHubLog = (BlockState) distance.invoke(null, originalLeaf, level(Map.of(POS.north(), variant("acacia_log").defaultBlockState())), POS);
            require(nativeOnHubLog.getValue(LeavesBlock.DISTANCE) == 1, "vanilla leaves kept by variant logs");
            var wet = detached.setValue(LeavesBlock.WATERLOGGED, true);
            var wetConnected = (BlockState) distance.invoke(null, wet, level(Map.of(POS.east(), nativeOnHubLog)), POS);
            require(wetConnected.getValue(LeavesBlock.DISTANCE) == 2 && wetConnected.getFluidState().isSource(), "mixed leaf chain and wetness " + wood);
            TICKS.clear();
            edge(wetConnected, Direction.EAST, Blocks.AIR.defaultBlockState(), Map.of());
            require(TICKS.contains(leaf) && TICKS.contains(Fluids.WATER), "neighbor change schedules leaf and water updates " + wood);
        }

        var sapling = (SaplingBlock) variant("acacia_sapling");
        var sprout = sapling.defaultBlockState();
        require(sprout.getValue(SaplingBlock.STAGE) == 0 && sprout.cycle(SaplingBlock.STAGE).getValue(SaplingBlock.STAGE) == 1,
            "native acacia stages");
        require(sprout.canSurvive(level(Map.of(POS.below(), variant("dirt").defaultBlockState())), POS)
            && !sprout.canSurvive(level(Map.of()), POS), "acacia soil support");
        var growerField = SaplingBlock.class.getDeclaredField("treeGrower");
        growerField.setAccessible(true);
        var grower = (TreeGrower) growerField.get(sapling);
        require(growerField.get(Blocks.ACACIA_SAPLING) == TreeGrower.ACACIA && grower != TreeGrower.ACACIA, "vanilla acacia grower remains untouched");
        var pick = TreeGrower.class.getDeclaredMethod("getConfiguredFeature", RandomSource.class, boolean.class);
        pick.setAccessible(true);
        var mega = TreeGrower.class.getDeclaredMethod("getConfiguredMegaFeature", RandomSource.class);
        mega.setAccessible(true);
        for (boolean flowers : List.of(false, true)) {
            require(pick.invoke(grower, RANDOM, flowers) == HubMaterialBlocks.ACACIA_TREE, "old sapling chooses only historical acacia variety");
            require(Identifier.withDefaultNamespace("acacia").equals(((ResourceKey<?>) pick.invoke(TreeGrower.ACACIA, RANDOM, flowers)).identifier()),
                "ordinary acacia keeps the original feature");
        }
        require(mega.invoke(grower, RANDOM) == null && mega.invoke(TreeGrower.ACACIA, RANDOM) == null, "neither acacia has a mega variety");

        var lookup = VanillaRegistries.createWorldLookup();
        var original = (TreeFeature) lookup.lookupOrThrow(Registries.FEATURE)
            .getOrThrow(ResourceKey.create(Registries.FEATURE, Identifier.withDefaultNamespace("acacia"))).value();
        try (var stream = HubMaterialBlocksRegression.class.getResourceAsStream("/data/arcana/worldgen/feature/hub_material/acacia.json");
             var reader = new InputStreamReader(Objects.requireNonNull(stream), StandardCharsets.UTF_8)) {
            var context = lookup.createSerializationContext(JsonOps.INSTANCE);
            var encoded = JsonParser.parseReader(reader).getAsJsonObject();
            var tree = (TreeFeature) Feature.DIRECT_CODEC.parse(context, encoded).getOrThrow();
            require(tree.trunkProvider().value().getState(null, RANDOM, POS) == variant("acacia_log").defaultBlockState(), "tree grows old acacia logs");
            require(tree.foliageProvider().value().getState(null, RANDOM, POS) == variant("acacia_leaves").defaultBlockState(), "tree grows old acacia leaves");
            var sameShape = new TreeFeature(original.trunkProvider(), tree.trunkPlacer(), original.foliageProvider(), tree.foliagePlacer(),
                tree.rootPlacer(), tree.minimumSize(), tree.decorators(), tree.ignoreVines(), tree.belowTrunkProvider());
            require(Feature.DIRECT_CODEC.encodeStart(context, original).getOrThrow()
                .equals(Feature.DIRECT_CODEC.encodeStart(context, sameShape).getOrThrow()), "native acacia shape and soil preserved exactly");
        }
    }

    private static void verifyBonemealOffspring() throws Exception {
        var normal = VegetationPlacements.GRASS_BONEMEAL;
        require(HubMaterialBlocks.grassBonemealFeature(Blocks.GRASS_BLOCK.defaultBlockState(), normal) == normal
            && HubMaterialBlocks.grassBonemealFeature(Blocks.DIRT.defaultBlockState(), normal) == normal,
            "vanilla bonemeal key stays unchanged");
        require(HubMaterialBlocks.grassBonemealFeature(variant("grass_block").defaultBlockState(), normal) == HubMaterialBlocks.GRASS_BONEMEAL,
            "grass bonemeal on historical soil uses historical plant offspring");
        var lookup = VanillaRegistries.createWorldLookup();
        var context = lookup.createSerializationContext(JsonOps.INSTANCE);
        var source = lookup.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(normal).value();
        var stem = ResourceKey.create(Registries.FEATURE, Identifier.fromNamespaceAndPath("arcana", "hub_material/grass"));
        var encoded = PlacedFeature.DIRECT_CODEC.encodeStart(context, source).getOrThrow().getAsJsonObject();
        encoded.addProperty("feature", stem.identifier().toString());
        require(encoded.equals(resourceJson("/data/arcana/worldgen/placed_feature/hub_material/grass_bonemeal.json")),
            "private grass feature keeps vanilla placement filters");
        var feature = (SimpleBlockFeature) Feature.DIRECT_CODEC.parse(context,
            resourceJson("/data/arcana/worldgen/feature/hub_material/grass.json")).getOrThrow();
        require(feature.toPlace().value().getState(null, RANDOM, POS) == variant("short_grass").defaultBlockState(), "bonemeal plants historical short grass");
    }

    private static void verifyScopedTransitions() {
        var nativeDirt = BuiltInRegistries.BLOCK.getResourceKey(Blocks.DIRT).orElseThrow();
        var restoredDirt = ResourceKey.create(Registries.BLOCK, targetId("dirt"));
        var grass = variant("grass_block");
        var dirt = variant("dirt");
        require(HubMaterialBlocks.grassDecayBase(grass, nativeDirt) == restoredDirt, "restored grass decays to restored dirt");
        require(HubMaterialBlocks.grassDecayBase(Blocks.GRASS_BLOCK, nativeDirt) == nativeDirt, "vanilla decay unchanged");
        require(HubMaterialBlocks.matchesGrassSpreadBase(Blocks.DIRT.defaultBlockState(), dirt)
            && HubMaterialBlocks.matchesGrassSpreadBase(dirt.defaultBlockState(), Blocks.DIRT)
            && !HubMaterialBlocks.matchesGrassSpreadBase(variant("coarse_dirt").defaultBlockState(), Blocks.DIRT), "growth crosses seam but not coarse dirt");
        var snowy = Blocks.GRASS_BLOCK.defaultBlockState().setValue(SnowyBlock.SNOWY, true);
        require(HubMaterialBlocks.grassSpreadOutput(snowy, dirt.defaultBlockState()) == grass.defaultBlockState().setValue(SnowyBlock.SNOWY, true),
            "retains destination family and computed snow state");
        require(HubMaterialBlocks.grassSpreadOutput(grass.defaultBlockState(), Blocks.DIRT.defaultBlockState()) == Blocks.GRASS_BLOCK.defaultBlockState(),
            "does not retag vanilla dirt when grass crosses seam");
        require(HubMaterialBlocks.matchesGrassBonemealSoil(grass.defaultBlockState(), Blocks.GRASS_BLOCK)
            && HubMaterialBlocks.matchesGrassBonemealPlant(variant("short_grass").defaultBlockState(), Blocks.SHORT_GRASS), "mixed grass bonemeal spreads natively");
        require(HubMaterialBlocks.tallPlantProduct(variant("fern").defaultBlockState()) == variant("large_fern")
            && HubMaterialBlocks.tallPlantProduct(variant("short_grass").defaultBlockState()) == variant("tall_grass")
            && HubMaterialBlocks.tallPlantProduct(Blocks.FERN.defaultBlockState()) == null, "two distinct restored growth pairs only");
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak")) {
            for (String form : List.of("log", "wood")) {
                String path = wood + "_" + form;
                for (Direction.Axis axis : Direction.Axis.values()) {
                    var strip = HubMaterialBlocks.strippedLog(variant(path).defaultBlockState().setValue(RotatedPillarBlock.AXIS, axis));
                    require(strip.getBlock() == variant("stripped_" + path) && strip.getValue(RotatedPillarBlock.AXIS) == axis, "stripping keeps ID and axis " + path);
                }
            }
        }
        require(HubMaterialBlocks.strippedLog(Blocks.OAK_LOG.defaultBlockState()) == null, "vanilla stripping not overridden");
        require(HubMaterialBlocks.tilledCoarseDirt(variant("coarse_dirt").defaultBlockState()) == dirt.defaultBlockState()
            && HubMaterialBlocks.tilledCoarseDirt(Blocks.COARSE_DIRT.defaultBlockState()) == null, "coarse dirt tilling stays scoped");
    }

    @SuppressWarnings("unchecked")
    private static void verifyComponentDefaults() throws Exception {
        var lookup = new RegistrySetBuilder().add(Registries.PREDICATE, LootPredicates::bootstrap)
            .add(Registries.CONTEXT_INT_PROVIDER, ContextIntProviders::bootstrap)
            .build(VanillaRegistries.createWorldLookup());
        // Use the registered vanilla and Arcana initializers with the real component lookup;
        // unrelated items would need the rest of the server's dynamic registries.
        Map<ResourceKey<?>, DataComponentMap.Builder> pending = new HashMap<>();
        HubMaterialBlocks.sources().forEach((id, block) -> {
            pending.put(ResourceKey.create(Registries.ITEM, id), DataComponentMap.builder());
            pending.put(BuiltInRegistries.ITEM.getResourceKey(block.asItem()).orElseThrow(), DataComponentMap.builder());
        });
        var initializers = DataComponentInitializers.class.getDeclaredField("initializers");
        initializers.setAccessible(true);
        for (var entry : (List<?>) initializers.get(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS)) {
            var keyMethod = entry.getClass().getDeclaredMethod("key");
            keyMethod.setAccessible(true);
            var key = (ResourceKey<Object>) keyMethod.invoke(entry);
            var builder = pending.get(key);
            if (builder == null) continue;
            var initializer = entry.getClass().getDeclaredMethod("initializer");
            initializer.setAccessible(true);
            ((DataComponentInitializers.Initializer<Object>) initializer.invoke(entry)).run(builder, lookup, key);
        }
        HubMaterialBlocks.copyNativeItemComponents(pending);
        int nontrivial = 0;
        var names = Set.of(DataComponents.ITEM_NAME, DataComponents.ITEM_MODEL);
        for (var entry : HubMaterialBlocks.sources().entrySet()) {
            var original = pending.get(BuiltInRegistries.ITEM.getResourceKey(entry.getValue().asItem()).orElseThrow()).build();
            var copy = pending.get(ResourceKey.create(Registries.ITEM, entry.getKey())).build();
            require(copy.get(DataComponents.ITEM_MODEL).equals(entry.getKey()), "private item model " + entry.getKey());
            require(!copy.get(DataComponents.ITEM_NAME).equals(original.get(DataComponents.ITEM_NAME)), "private item translation " + entry.getKey());
            require(original.keySet().equals(copy.keySet()), "exact vanilla component types " + entry.getKey());
            for (var component : original) if (!names.contains(component.type())) {
                require(Objects.equals(copy.get(component.type()), component.value()), "native component parity " + component.type());
            }
            if (original.has(DataComponents.COOKING_FUEL) || original.has(DataComponents.COMPOSTABLE)) nontrivial++;
        }
        require(nontrivial > 50, "fuel and compost defaults exercised");
    }

    private static BlockState edge(BlockState state, Direction direction, BlockState neighbor, Map<BlockPos, BlockState> other) {
        var pos = POS.relative(direction);
        Map<BlockPos, BlockState> positions = new HashMap<>(other);
        positions.put(pos, neighbor);
        positions.put(POS, state);
        return state.updateShape(level(positions), TICK_ACCESS, POS, direction, pos, neighbor, RANDOM);
    }

    private static LevelAccessor level(Map<BlockPos, BlockState> blocks) {
        return (LevelAccessor) Proxy.newProxyInstance(HubMaterialBlocksRegression.class.getClassLoader(),
            new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getBlockState" -> blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState());
                case "getFluidState" -> blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState()).getFluidState();
                case "getBlockEntity" -> null;
                case "getMinY" -> -64;
                case "getHeight" -> 384;
                case "isOutsideBuildHeight" -> false;
                case "isInsideBuildHeight" -> true;
                default -> throw new AssertionError("Unexpected level access: " + method);
            });
    }

    private static JsonObject sources(String file) throws Exception {
        return resourceJson("/arcana/" + file).getAsJsonObject("sources");
    }

    private static JsonObject resourceJson(String file) throws Exception {
        try (var stream = HubMaterialBlocksRegression.class.getResourceAsStream(file);
             var reader = new InputStreamReader(Objects.requireNonNull(stream, file), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static Identifier targetId(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }

    private static Block variant(String path) {
        return BuiltInRegistries.BLOCK.getOptional(targetId(path)).orElseThrow();
    }

    private static String suffix(BlockState state) {
        String serialized = BlockStateParser.serialize(state);
        int start = serialized.indexOf('[');
        return start < 0 ? "" : serialized.substring(start);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
