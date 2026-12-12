package dev.mcharry.arcana.beast.coast;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.nature.care.NatureCare;
import java.util.function.Function;
import net.fabricmc.fabric.api.biome.v1.*;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;

public final class CoastBeasts {
    private CoastBeasts() {}
    public enum Kind { MURTLAP, CLABBERT, BILLYWIG, GLUMBUMBLE }
    public static final EntityType<CoastBeast> MURTLAP = type(Kind.MURTLAP, .65f, .48f);
    public static final EntityType<CoastBeast> CLABBERT = type(Kind.CLABBERT, .75f, .76f);
    public static final EntityType<CoastBeast> BILLYWIG = type(Kind.BILLYWIG, .44f, .48f);
    public static final EntityType<CoastBeast> GLUMBUMBLE = type(Kind.GLUMBUMBLE, .52f, .38f);
    public static final Item MURTLAP_EGG = egg("murtlap", MURTLAP), CLABBERT_EGG = egg("clabbert", CLABBERT), BILLYWIG_EGG = egg("billywig", BILLYWIG), GLUMBUMBLE_EGG = egg("glumbumble", GLUMBUMBLE);
    public static final Item CARE_DRESSING = material("murtlap_care_dressing", p -> new NatureCare.Medicine(p, 8, "dressing"));
    public static final Item SYRUP = material("glumbumble_syrup", NatureCare.Syrup::new);

    private static EntityType<CoastBeast> type(Kind kind, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(kind.name().toLowerCase(java.util.Locale.ROOT)));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.<CoastBeast>of((t,l) -> new CoastBeast(t,l,kind), MobCategory.CREATURE).sized(w,h).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
    }
    private static Item egg(String id, EntityType<?> type) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id + "_spawn_egg"));
        return Registry.register(BuiltInRegistries.ITEM,key,new SpawnEggItem(new Item.Properties().setId(key).component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type,new CompoundTag()))));
    }
    private static Item material(String id, Function<Item.Properties,Item> factory) {
        var key = ResourceKey.create(Registries.ITEM,Arcana.id(id));
        return Registry.register(BuiltInRegistries.ITEM,key,factory.apply(new Item.Properties().setId(key)));
    }
    public static void init() {
        for (var type : java.util.List.of(MURTLAP,CLABBERT,BILLYWIG,GLUMBUMBLE)) {
            FabricDefaultAttributeRegistry.register(type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, type == CLABBERT ? 16 : 10).add(Attributes.MOVEMENT_SPEED, .25));
            SpawnPlacements.register(type, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (t,l,r,p,g) -> l.getMaxLocalRawBrightness(p) >= 9 && l.getBlockState(p.below()).isSolidRender());
        }
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.BEACH,Biomes.STONY_SHORE), MobCategory.CREATURE,MURTLAP,3,1,2);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.JUNGLE,Biomes.BAMBOO_JUNGLE), MobCategory.CREATURE,CLABBERT,3,2,3);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.MEADOW), MobCategory.CREATURE,BILLYWIG,3,1,2);
        BiomeModifications.addSpawn(BiomeSelectors.includeByKey(Biomes.FLOWER_FOREST), MobCategory.CREATURE,GLUMBUMBLE,3,1,2);
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(o -> {o.accept(MURTLAP_EGG);o.accept(CLABBERT_EGG);o.accept(BILLYWIG_EGG);o.accept(GLUMBUMBLE_EGG);});
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS).register(o -> {o.accept(CARE_DRESSING);o.accept(SYRUP);});
    }
}
