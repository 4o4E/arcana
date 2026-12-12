package dev.mcharry.arcana.beast.lake;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;

public final class LakeBeasts {
    private LakeBeasts() {}
    public static final EntityType<Ramora> RAMORA = type("ramora", Ramora::new, .72f, .37f);
    public static final EntityType<Kelpie> KELPIE = type("kelpie", Kelpie::new, 1.15f, 1.65f);
    public static final Item RAMORA_EGG = egg("ramora", RAMORA), KELPIE_EGG = egg("kelpie", KELPIE);

    private static <T extends LakeAnimal> EntityType<T> type(String id, EntityType.EntityFactory<T> factory, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, MobCategory.WATER_CREATURE)
                .sized(w, h).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
    }
    private static Item egg(String id, EntityType<?> type) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id + "_spawn_egg"));
        return Registry.register(BuiltInRegistries.ITEM, key, new SpawnEggItem(new Item.Properties().setId(key)
                .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
    }
    public static void init() {
        FabricDefaultAttributeRegistry.register(RAMORA, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 8).add(Attributes.MOVEMENT_SPEED, .9));
        FabricDefaultAttributeRegistry.register(KELPIE, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 24).add(Attributes.MOVEMENT_SPEED, .85));
        SpawnPlacements.register(RAMORA, SpawnPlacementTypes.IN_WATER, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, WaterAnimal::checkSurfaceWaterAnimalSpawnRules);
        SpawnPlacements.register(KELPIE, SpawnPlacementTypes.IN_WATER, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, WaterAnimal::checkSurfaceWaterAnimalSpawnRules);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.OCEAN, Biomes.LUKEWARM_OCEAN), MobCategory.WATER_CREATURE, RAMORA, 5, 1, 2);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.RIVER, Biomes.SWAMP), MobCategory.WATER_CREATURE, KELPIE, 2, 1, 1);
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(o -> { o.accept(RAMORA_EGG); o.accept(KELPIE_EGG); });
    }
}
