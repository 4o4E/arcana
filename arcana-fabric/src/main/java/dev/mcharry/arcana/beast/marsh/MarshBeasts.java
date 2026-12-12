package dev.mcharry.arcana.beast.marsh;


import java.util.function.Function;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

public final class MarshBeasts {
    private MarshBeasts() {}
    public static final EntityType<Grindylow> GRINDYLOW = type("grindylow", Grindylow::new, MobCategory.WATER_CREATURE, .68f, .92f);
    public static final EntityType<Plimpy> PLIMPY = type("plimpy", Plimpy::new, MobCategory.WATER_AMBIENT, .55f, .62f);
    public static final EntityType<Dugbog> DUGBOG = type("dugbog", Dugbog::new, MobCategory.CREATURE, 1.06f, .51f);
    public static final Item GRINDYLOW_EGG = egg("grindylow", GRINDYLOW), PLIMPY_EGG = egg("plimpy", PLIMPY), DUGBOG_EGG = egg("dugbog", DUGBOG);
    public static final Item PLIMPY_BUCKET = item("plimpy_bucket", p -> new MobBucketItem(PLIMPY, Fluids.WATER, SoundEvents.BUCKET_EMPTY_FISH, p.stacksTo(1)));
    public static final Item BOG_BARK = item("bog_bark", Item::new);

    private static <T extends Mob> EntityType<T> type(String name, EntityType.EntityFactory<T> factory, MobCategory category, float width, float height) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, net.minecraft.resources.Identifier.fromNamespaceAndPath("arcana",name));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, category).sized(width, height).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
    }
    private static Item egg(String name, EntityType<?> type) {
        return item(name + "_spawn_egg", p -> new SpawnEggItem(p.component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
    }
    private static Item item(String id, Function<Item.Properties, Item> factory) {
        var key = ResourceKey.create(Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath("arcana",id));
        return Registry.register(BuiltInRegistries.ITEM, key, factory.apply(new Item.Properties().setId(key)));
    }
    static boolean reeds(LevelReader level, BlockPos center) {
        for (BlockPos p : BlockPos.betweenClosed(center.offset(-2,-2,-2), center.offset(2,1,2))) {
            var s = level.getBlockState(p);
            if (s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS) || s.is(Blocks.KELP) || s.is(Blocks.KELP_PLANT)) return true;
        }
        return false;
    }
    static boolean shallows(LevelReader level, BlockPos p) {
        return level.getFluidState(p).is(FluidTags.WATER) && level.canSeeSkyFromBelowWater(p) && !level.getFluidState(p.above(4)).is(FluidTags.WATER);
    }
    public static void init() {
        FabricDefaultAttributeRegistry.register(GRINDYLOW, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 14).add(Attributes.MOVEMENT_SPEED, .24));
        FabricDefaultAttributeRegistry.register(PLIMPY, Plimpy.createAttributes().add(Attributes.MAX_HEALTH, 6));
        FabricDefaultAttributeRegistry.register(DUGBOG, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 16).add(Attributes.MOVEMENT_SPEED, .24));
        var shallow = BiomeSelectors.includeByKey(Biomes.RIVER, Biomes.SWAMP, Biomes.MANGROVE_SWAMP);
        SpawnPlacements.register(GRINDYLOW, SpawnPlacementTypes.IN_WATER, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (t,l,r,p,g) -> shallows(l,p) && reeds(l,p));
        SpawnPlacements.register(PLIMPY, SpawnPlacementTypes.IN_WATER, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (t,l,r,p,g) -> shallows(l,p));
        SpawnPlacements.register(DUGBOG, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (t,l,r,p,g) -> l.canSeeSky(p) && l.getMaxLocalRawBrightness(p) >= 9);
        BiomeModifications.addSpawn(shallow, MobCategory.WATER_CREATURE, GRINDYLOW, 2, 1, 1);
        BiomeModifications.addSpawn(shallow, MobCategory.WATER_AMBIENT, PLIMPY, 12, 2, 4);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.SWAMP, Biomes.MANGROVE_SWAMP), MobCategory.CREATURE, DUGBOG, 3, 1, 2);
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(out -> {out.accept(GRINDYLOW_EGG); out.accept(PLIMPY_EGG); out.accept(DUGBOG_EGG);});
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(out -> {out.accept(PLIMPY_BUCKET); out.accept(BOG_BARK);});
    }
}
