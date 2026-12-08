package dev.mcharry.arcana.decor.material.sample;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityType;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Selected Hub materials that retain the vanilla state and gameplay contracts. */
public final class HubMaterialSamples {
    private static final String MAP = "/arcana/hub-material-samples-map.json";
    private static Map<Identifier, Block> sources = Map.of();
    private static BannerItem redBannerItem;
    private static BlockItem cocoaBeans;
    private static BlockItem cocoaPottery;
    private static CocoaBlock cocoa;

    private HubMaterialSamples() {}

    public static void init() {
        if (!sources.isEmpty()) throw new IllegalStateException("Hub material samples registered twice");
        var standingSource = Blocks.BANNER.pick(DyeColor.RED);
        var wallSource = Blocks.WALL_BANNER.pick(DyeColor.RED);
        var declared = declarations();
        if (!Set.copyOf(declared.values()).equals(Set.of(standingSource, wallSource, Blocks.COCOA)) || declared.size() != 3) {
            throw new IllegalStateException("Unexpected blocks in " + MAP);
        }
        for (var id : List.of(id("red_banner"), id("red_wall_banner"), id("cocoa"), id("cocoa_beans"), id("cocoa_pottery"))) {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material sample " + id);
            }
        }

        var standing = registerBlock("red_banner", new BannerBlock(DyeColor.RED, properties(standingSource, "red_banner", "red_banner")));
        var wall = registerBlock("red_wall_banner", new WallBannerBlock(DyeColor.RED, properties(wallSource, "red_wall_banner", "red_banner")));
        var bannerType = BlockEntityTypes.BANNER;
        ((FabricBlockEntityType) bannerType).addValidBlock(standing);
        ((FabricBlockEntityType) bannerType).addValidBlock(wall);
        if (!bannerType.isValid(standing.defaultBlockState()) || !bannerType.isValid(wall.defaultBlockState())) {
            throw new IllegalStateException("The original banner entity rejected an Arcana banner");
        }
        var bannerKey = itemKey("red_banner");
        redBannerItem = Registry.register(BuiltInRegistries.ITEM, bannerKey,
            new BannerItem(standing, wall, new Item.Properties().setId(bannerKey)
                .overrideDescription(Items.BANNER.pick(DyeColor.RED).getDescriptionId())
                .cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_BLOCKS).stacksTo(16)
                .component(DataComponents.BANNER_PATTERNS, BannerPatternLayers.EMPTY)));

        cocoa = registerBlock("cocoa", new CocoaBlock(properties(Blocks.COCOA, "cocoa", "cocoa")));
        var beansKey = itemKey("cocoa_beans");
        // The beans have an item description and compost value, but no food component or second pod item.
        cocoaBeans = Registry.register(BuiltInRegistries.ITEM, beansKey, new BlockItem(cocoa,
            new Item.Properties().setId(beansKey).overrideDescription(Items.COCOA_BEANS.getDescriptionId())
                .compostable(ContextIntProviders.COMPOSTABLE_MEDIUM)));

        var pottery = registerBlock("cocoa_pottery", new HubCocoaPotteryBlock(properties(Blocks.COCOA, "cocoa_pottery", "cocoa_pottery")));
        var potteryKey = itemKey("cocoa_pottery");
        cocoaPottery = Registry.register(BuiltInRegistries.ITEM, potteryKey, new BlockItem(pottery,
            new Item.Properties().setId(potteryKey).useBlockDescriptionPrefix()));
        sources = Map.copyOf(declared);
    }

    /** Registry ownership only, not a blanket migration rule for either source family. */
    public static Map<Identifier, Block> sources() {
        return sources;
    }

    /** The banner here is blank for crafting; the picked stack uses that same item. */
    public static List<BlockItem> items() {
        return List.of(redBannerItem, cocoaBeans, cocoaPottery);
    }

    public static ItemStack patternedRedBanner(HolderLookup.Provider registries) {
        var patterns = new BannerPatternLayers.Builder()
            .add(registries.lookupOrThrow(Registries.BANNER_PATTERN).getOrThrow(BannerPatterns.GRADIENT_UP), DyeColor.BLACK)
            .build();
        var item = new ItemStack(redBannerItem);
        item.set(DataComponents.BANNER_PATTERNS, patterns);
        return item;
    }

    /** An exact payload predicate. Do not convert an unpatterned or differently patterned vanilla banner. */
    public static boolean isPickedBanner(BannerPatternLayers patterns) {
        return patterns.layers().size() == 1 && patterns.layers().getFirst().color() == DyeColor.BLACK
            && patterns.layers().getFirst().pattern().is(BannerPatterns.GRADIENT_UP);
    }

    /** Only the Arcana crop may additionally attach to the project's frozen jungle-log copies. */
    public static boolean supportsCocoaOnPhysicalWood(Object crop, BlockState support) {
        if (cocoa == null || crop != cocoa) return false;
        var source = HubPhysicalDecorations.sources().get(BuiltInRegistries.BLOCK.getKey(support.getBlock()));
        if (source == null) return false;
        var wood = source.getBlock();
        return wood == Blocks.JUNGLE_LOG || wood == Blocks.JUNGLE_WOOD
            || wood == Blocks.STRIPPED_JUNGLE_LOG || wood == Blocks.STRIPPED_JUNGLE_WOOD;
    }

    private static Map<Identifier, Block> declarations() {
        try (var stream = Objects.requireNonNull(HubMaterialSamples.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources", "decorations"))) throw new IllegalStateException("Invalid " + MAP);
            var decorations = root.getAsJsonObject("decorations");
            if (!decorations.keySet().equals(Set.of(id("cocoa_pottery").toString()))
                || !decorations.get(id("cocoa_pottery").toString()).getAsString().equals(id("cocoa").toString())) {
                throw new IllegalStateException("Invalid cocoa decoration alias in " + MAP);
            }
            var result = new LinkedHashMap<Identifier, Block>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !target.equals(id(source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material sample: " + entry);
                }
                result.put(target, BuiltInRegistries.BLOCK.getOptional(source).orElseThrow());
            });
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }

    private static Block.Properties properties(Block source, String path, String drop) {
        return Block.Properties.ofFullCopy(source).setId(ResourceKey.create(Registries.BLOCK, id(path)))
            .overrideDescription(source.getDescriptionId())
            .overrideLootTable(Optional.of(ResourceKey.create(Registries.LOOT_TABLE, id(drop).withPrefix("blocks/"))));
    }

    private static <T extends Block> T registerBlock(String path, T block) {
        return Registry.register(BuiltInRegistries.BLOCK, id(path), block);
    }

    private static ResourceKey<Item> itemKey(String path) {
        return ResourceKey.create(Registries.ITEM, id(path));
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }
}
