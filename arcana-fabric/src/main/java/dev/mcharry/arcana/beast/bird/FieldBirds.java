package dev.mcharry.arcana.beast.bird;

import com.mojang.serialization.Codec;
import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;

public final class FieldBirds {
    private FieldBirds() {}
    static final AttachmentType<Integer> SNIDGET_VIEWS = AttachmentRegistry.create(
            Arcana.id("snidget_views"), b -> b.persistent(Codec.intRange(0,15)).copyOnDeath());
    public enum Kind {
        DIRICAWL("diricawl", .78f, .84f, Biomes.BIRCH_FOREST),
        FWOOPER("fwooper", .46f, .76f, Biomes.FLOWER_FOREST),
        AUGUREY("augurey", .52f, 1.05f, Biomes.SWAMP),
        SNIDGET("golden_snidget", .26f, .29f, Biomes.MEADOW);
        public final String id;
        public final EntityType<FieldBird> type;
        public final Item egg;
        final ResourceKey<Biome> habitat;
        Kind(String id, float width, float height, ResourceKey<Biome> habitat) {
            this.id = id;
            this.habitat = habitat;
            var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
            type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.<FieldBird>of(
                    (t, l) -> new FieldBird(t, l, this), MobCategory.CREATURE).sized(width, height)
                    .clientTrackingRange(8).updateInterval(1).noLootTable().build(key));
            var ek = ResourceKey.create(Registries.ITEM, Arcana.id(id + "_spawn_egg"));
            egg = Registry.register(BuiltInRegistries.ITEM, ek, new SpawnEggItem(new Item.Properties().setId(ek)
                    .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
        }
    }
    private static final ResourceKey<Item> PLUME_KEY = ResourceKey.create(Registries.ITEM, Arcana.id("fwooper_plume"));
    public static final Item PLUME = Registry.register(BuiltInRegistries.ITEM, PLUME_KEY, new Item(new Item.Properties().setId(PLUME_KEY)));

    public static void init() {
        for (Kind k : Kind.values()) {
            FabricDefaultAttributeRegistry.register(k.type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, k == Kind.DIRICAWL ? 12 : 6)
                    .add(Attributes.MOVEMENT_SPEED, .22));
            SpawnPlacements.register(k.type, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    (type, level, reason, pos, rng) -> level.getBlockState(pos.below()).is(BlockTags.ANIMALS_SPAWNABLE_ON)
                            && level.getRawBrightness(pos, 0) > 8);
            BiomeModifications.addSpawn(BiomeSelectors.includeByKey(k.habitat), MobCategory.CREATURE, k.type, 3, 1, 1);
        }
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(out -> {
            for (Kind k : Kind.values()) out.accept(k.egg);
        });
    }
}
