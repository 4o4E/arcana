package dev.mcharry.arcana.decor.material;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ColorRGBA;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.DryVegetationBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.GlazedTerracottaBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.NetherrackBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SandBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TallGrassBlock;
import net.minecraft.world.level.block.TintedParticleLeavesBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.grower.TreeGrower;
import net.minecraft.world.level.block.sounds.AmbientLeavesBlockSoundPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/** Native physical registrations for the separately audited historical material allowlist. */
public final class HubMaterialBlocks {
    private static final String MAP = "/arcana/hub-material-blocks-map.json";
    static final ResourceKey<Feature> ACACIA_TREE = ResourceKey.create(Registries.FEATURE,
        Identifier.fromNamespaceAndPath("arcana", "hub_material/acacia"));
    static final ResourceKey<PlacedFeature> GRASS_BONEMEAL = ResourceKey.create(Registries.PLACED_FEATURE,
        Identifier.fromNamespaceAndPath("arcana", "hub_material/grass_bonemeal"));
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<Block, Block> VARIANTS = new IdentityHashMap<>();
    private static final Map<Block, Block> STRIPPED = new IdentityHashMap<>();
    private static final Map<ResourceKey<Item>, ResourceKey<Item>> ITEM_SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();

    private HubMaterialBlocks() {}

    /** Run after HubExtendedBlocks so the red and lime powders can retain its established IDs. */
    public static void init() {
        var fire = FlammableBlockRegistry.getDefaultInstance();
        register((source, target) -> {
            var entry = fire.get(source);
            if (entry != null) fire.add(target, entry);
        });
    }

    static void register(BiConsumer<Block, Block> registerFire) {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub materials have already been registered");
        var declarations = declarations();
        // Concrete powder stores its hardened Block, so register all possible targets first.
        declarations.forEach((id, source) -> {
            if (!(source instanceof ConcretePowderBlock)) registerOne(id, source, registerFire);
        });
        declarations.forEach((id, source) -> {
            if (source instanceof ConcretePowderBlock) registerOne(id, source, registerFire);
        });
        for (var entry : SOURCES.entrySet()) {
            String path = BuiltInRegistries.BLOCK.getKey(entry.getValue()).getPath();
            if (entry.getValue() instanceof RotatedPillarBlock && (path.endsWith("_log") || path.endsWith("_wood"))
                && !path.startsWith("stripped_")) {
                Block stripped = VARIANTS.get(vanilla("stripped_" + path));
                if (stripped == null) throw new IllegalStateException("Missing stripped Hub material counterpart: " + path);
                STRIPPED.put(VARIANTS.get(entry.getValue()), stripped);
            }
        }
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Arcana registry IDs mapped to the vanilla source blocks. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    private static Map<Identifier, Block> declarations() {
        try (var input = Objects.requireNonNull(HubMaterialBlocks.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(java.util.Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft")
                    || !target.equals(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material mapping: " + entry);
                }
                result.put(target, vanilla(source.getPath()));
            });
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Hub material declarations", e);
        }
    }

    private static void registerOne(Identifier id, Block source, BiConsumer<Block, Block> registerFire) {
        var itemSource = source.asItem();
        if (source.defaultBlockState().hasBlockEntity() || source instanceof LiquidBlock || itemSource == Items.AIR) {
            throw new IllegalStateException("Not an ordinary material: " + BuiltInRegistries.BLOCK.getKey(source));
        }
        var blockKey = ResourceKey.create(Registries.BLOCK, id);
        var lootKey = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        var properties = Block.Properties.ofFullCopy(source).setId(blockKey).overrideLootTable(Optional.of(lootKey));
        Block block = makeBlock(source, properties);
        if (block.getClass() != source.getClass()) throw new IllegalStateException("Non-native factory for " + id);
        var itemKey = ResourceKey.create(Registries.ITEM, id);
        var itemProperties = new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()
            .requiredFeatures(itemSource.requiredFeatures()).craftRemainder(itemSource.getCraftingRemainder());
        if (itemSource.getClass() != DoubleHighBlockItem.class && itemSource.getClass() != BlockItem.class) {
            throw new IllegalStateException("Unsupported native block item: " + id + " (" + itemSource.getClass().getName() + ")");
        }
        Registry.register(BuiltInRegistries.BLOCK, blockKey, block);
        BlockItem item = Registry.register(BuiltInRegistries.ITEM, itemKey, itemSource instanceof DoubleHighBlockItem
            ? new DoubleHighBlockItem(block, itemProperties) : new BlockItem(block, itemProperties));
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
        SOURCES.put(id, source);
        VARIANTS.put(source, block);
        ITEM_SOURCES.put(itemKey, BuiltInRegistries.ITEM.getResourceKey(itemSource).orElseThrow());
        registerFire.accept(source, block);
    }

    private static Block makeBlock(Block source, Block.Properties p) {
        // Only vanilla's exact Block class uses Block::new. Visual full cubes such as grass,
        // netherrack, sand, powder and pillars retain their respective native implementations.
        if (source.getClass() == Block.class) return new Block(p);
        String path = BuiltInRegistries.BLOCK.getKey(source).getPath();
        return switch (source) {
            case SandBlock sand -> new SandBlock(dustColor(sand), p);
            case ColoredFallingBlock falling -> new ColoredFallingBlock(dustColor(falling), p);
            case ConcretePowderBlock powder -> new ConcretePowderBlock(concreteFor(path), p);
            case GrassBlock grass -> new GrassBlock(p);
            case NetherrackBlock netherrack -> new NetherrackBlock(p);
            case RotatedPillarBlock pillar -> new RotatedPillarBlock(p);
            case FlowerBlock flower -> new FlowerBlock(flower.getSuspiciousEffects(), p);
            case DryVegetationBlock bush -> new DryVegetationBlock(p);
            case TallGrassBlock grass -> new TallGrassBlock(p);
            case DoublePlantBlock plant -> new DoublePlantBlock(p);
            case TintedParticleLeavesBlock leaves -> new TintedParticleLeavesBlock(0.01F, p);
            case LeavesBlock leaves when source == Blocks.SPRUCE_LEAVES ->
                new LeavesBlock(AmbientLeavesBlockSoundPlayer.noAmbientSound(), p);
            case SaplingBlock sapling when source == Blocks.ACACIA_SAPLING -> new SaplingBlock(acaciaGrower(), p);
            case StainedGlassBlock glass -> new StainedGlassBlock(glass.getColor(), p);
            case StainedGlassPaneBlock pane -> new StainedGlassPaneBlock(pane.getColor(), p);
            case TransparentBlock glass -> new TransparentBlock(p);
            case IronBarsBlock bars -> new IronBarsBlock(p);
            case FenceBlock fence -> new FenceBlock(p);
            case FenceGateBlock gate -> new FenceGateBlock(woodType(path.substring(0, path.length() - "_fence_gate".length())), p);
            case WallBlock wall -> new WallBlock(p);
            case SlabBlock slab -> new SlabBlock(p);
            case StairBlock stair -> new StairBlock(stairBase(path).defaultBlockState(), p);
            case DoorBlock door -> new DoorBlock(door.type(), p);
            case GlazedTerracottaBlock glazed -> new GlazedTerracottaBlock(p);
            default -> throw new IllegalArgumentException("Unsupported Hub material: " + path + " (" + source.getClass().getName() + ")");
        };
    }

    private static Block vanilla(String path) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(path))
            .orElseThrow(() -> new IllegalArgumentException("Unknown vanilla Hub material: " + path));
    }

    private static ColorRGBA dustColor(ColoredFallingBlock source) {
        return new ColorRGBA(source.getDustColor(source.defaultBlockState(), EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
    }

    private static Block concreteFor(String powderPath) {
        String path = powderPath.substring(0, powderPath.length() - "_powder".length());
        if (path.equals("red_concrete") || path.equals("lime_concrete")) {
            return BuiltInRegistries.BLOCK.getOptional(Identifier.fromNamespaceAndPath("arcana", "hub_extended/" + path))
                .orElseThrow(() -> new IllegalStateException("Register the existing Hub extension first: " + path));
        }
        return Objects.requireNonNull(VARIANTS.get(vanilla(path)), "Missing hardened Hub material: " + path);
    }

    private static TreeGrower acaciaGrower() {
        // Vanilla acacia selects one single-tree feature, also used for clearance, with no
        // flower/mega variants. Keep that shape and change only the emitted trunk/leaf IDs.
        return new TreeGrower(ACACIA_TREE.identifier().toString(), WeightedList.of(ACACIA_TREE),
            WeightedList.of(), WeightedList.of(), ACACIA_TREE);
    }

    private static WoodType woodType(String name) {
        return WoodType.values().filter(type -> type.name().equals(name)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown Hub fence gate wood type: " + name));
    }

    private static Block stairBase(String path) {
        return switch (path) {
            case "quartz_stairs" -> Blocks.QUARTZ_BLOCK;
            case "stone_brick_stairs" -> Blocks.STONE_BRICKS;
            case "red_sandstone_stairs" -> Blocks.RED_SANDSTONE;
            case "cobblestone_stairs" -> Blocks.COBBLESTONE;
            case "purpur_stairs" -> Blocks.PURPUR_BLOCK;
            case "nether_brick_stairs" -> Blocks.NETHER_BRICKS;
            case "prismarine_stairs" -> Blocks.PRISMARINE;
            case "dark_prismarine_stairs" -> Blocks.DARK_PRISMARINE;
            case "prismarine_brick_stairs" -> Blocks.PRISMARINE_BRICKS;
            case "brick_stairs" -> Blocks.BRICKS;
            case "oak_stairs" -> Blocks.OAK_PLANKS;
            case "spruce_stairs" -> Blocks.SPRUCE_PLANKS;
            case "birch_stairs" -> Blocks.BIRCH_PLANKS;
            case "jungle_stairs" -> Blocks.JUNGLE_PLANKS;
            case "dark_oak_stairs" -> Blocks.DARK_OAK_PLANKS;
            default -> throw new IllegalArgumentException("Unknown Hub stair base: " + path);
        };
    }

    // The following helpers are used only at specific, native hard-coded transitions. They
    // do not change vanilla BlockState equality/tag lookup or replace any existing Arcana IDs.
    public static ResourceKey<Block> grassDecayBase(Object grass, ResourceKey<Block> vanillaBase) {
        Block variant = VARIANTS.get(Blocks.GRASS_BLOCK);
        return variant != null && grass == variant
            ? BuiltInRegistries.BLOCK.getResourceKey(VARIANTS.get(Blocks.DIRT)).orElseThrow() : vanillaBase;
    }

    public static boolean matchesGrassSpreadBase(BlockState state, Object expectedBase) {
        return matchesMixed(state, expectedBase, Blocks.DIRT);
    }

    public static boolean matchesGrassBonemealSoil(BlockState state, Object expectedGrass) {
        return matchesMixed(state, expectedGrass, Blocks.GRASS_BLOCK);
    }

    public static boolean matchesGrassBonemealPlant(BlockState state, Object expectedPlant) {
        return matchesMixed(state, expectedPlant, Blocks.SHORT_GRASS);
    }

    public static ResourceKey<PlacedFeature> grassBonemealFeature(BlockState substrate, ResourceKey<PlacedFeature> vanilla) {
        return substrate.getBlock() == VARIANTS.get(Blocks.GRASS_BLOCK) ? GRASS_BONEMEAL : vanilla;
    }

    private static boolean matchesMixed(BlockState state, Object expected, Block source) {
        if (state.getBlock() == expected) return true;
        Block variant = VARIANTS.get(source);
        return variant != null && ((expected == source && state.is(variant)) || (expected == variant && state.is(source)));
    }

    public static BlockState grassSpreadOutput(BlockState placed, BlockState oldSoil) {
        var grass = VARIANTS.get(Blocks.GRASS_BLOCK);
        if (grass == null || (!placed.is(Blocks.GRASS_BLOCK) && !placed.is(grass))) return placed;
        if (oldSoil.is(VARIANTS.get(Blocks.DIRT))) return grass.withPropertiesOf(placed);
        if (oldSoil.is(Blocks.DIRT)) return Blocks.GRASS_BLOCK.withPropertiesOf(placed);
        return placed;
    }

    public static DoublePlantBlock tallPlantProduct(BlockState original) {
        var block = original.getBlock();
        if (block == VARIANTS.get(Blocks.SHORT_GRASS)) return (DoublePlantBlock) VARIANTS.get(Blocks.TALL_GRASS);
        if (block == VARIANTS.get(Blocks.FERN)) return (DoublePlantBlock) VARIANTS.get(Blocks.LARGE_FERN);
        return null;
    }

    public static BlockState strippedLog(BlockState original) {
        Block target = STRIPPED.get(original.getBlock());
        return target == null ? null : target.withPropertiesOf(original);
    }

    public static BlockState tilledCoarseDirt(BlockState original) {
        return original.getBlock() == VARIANTS.get(Blocks.COARSE_DIRT) ? VARIANTS.get(Blocks.DIRT).defaultBlockState() : null;
    }

    public static void copyNativeItemComponents(Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        ITEM_SOURCES.forEach((target, source) -> {
            var original = Objects.requireNonNull(pending.get(source), "Missing vanilla item components: " + source);
            var copy = Objects.requireNonNull(pending.get(target), "Missing Hub material item components: " + target);
            copy.addAll(original.build().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL));
        });
    }
}
