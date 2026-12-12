package dev.mcharry.arcana.beast.trail;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.biome.v1.*;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.levelgen.Heightmap;

public final class TrailBeasts {
    private TrailBeasts() {}
    public static final EntityType<Demiguise> DEMIGUISE = type("demiguise", Demiguise::new, .72f, 1.24f);
    public static final EntityType<Kneazle> KNEAZLE = type("kneazle", Kneazle::new, .56f, .65f);
    public static final EntityType<Crup> CRUP = type("crup", Crup::new, .56f, .61f);
    public static final EntityType<Unicorn> UNICORN = type("unicorn", Unicorn::new, 1.25f, 1.9f);
    public static final Item DEMIGUISE_EGG = egg("demiguise", DEMIGUISE), KNEAZLE_EGG = egg("kneazle", KNEAZLE),
            CRUP_EGG = egg("crup", CRUP), UNICORN_EGG = egg("unicorn", UNICORN);

    private static <T extends TrailBeast> EntityType<T> type(String id, EntityType.EntityFactory<T> factory, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, MobCategory.CREATURE)
                .sized(w,h).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
    }
    private static Item egg(String id, EntityType<?> type) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id + "_spawn_egg"));
        return Registry.register(BuiltInRegistries.ITEM, key, new SpawnEggItem(new Item.Properties().setId(key)
                .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
    }
    private static <T extends TrailBeast> void setup(EntityType<T> type, double hp, double speed, ResourceKey<Biome> habitat, int weight) {
        FabricDefaultAttributeRegistry.register(type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,hp)
                .add(Attributes.MOVEMENT_SPEED,speed).add(Attributes.FOLLOW_RANGE,16));
        SpawnPlacements.register(type, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (t, level, reason, pos, rng) -> level.getBlockState(pos.below()).is(BlockTags.ANIMALS_SPAWNABLE_ON)
                    && level.getRawBrightness(pos, 0) > 8 && (t != UNICORN || Unicorn.waterNearby(level,pos)));
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(habitat), MobCategory.CREATURE,type,weight,1,type == UNICORN ? 3 : 1);
    }
    public static void init() {
        setup(DEMIGUISE,18,.28,Biomes.JUNGLE,2); setup(KNEAZLE,12,.26,Biomes.PLAINS,3);
        setup(CRUP,14,.28,Biomes.MEADOW,2); setup(UNICORN,32,.32,Biomes.FLOWER_FOREST,2);
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(out -> {
            out.accept(DEMIGUISE_EGG); out.accept(KNEAZLE_EGG); out.accept(CRUP_EGG); out.accept(UNICORN_EGG);
        });
    }
}
