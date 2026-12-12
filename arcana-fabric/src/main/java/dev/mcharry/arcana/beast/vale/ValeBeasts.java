package dev.mcharry.arcana.beast.vale;

import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import dev.mcharry.arcana.Arcana;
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

public final class ValeBeasts {
    private ValeBeasts() {}
    public static final EntityType<Zouwu> ZOUWU = type("zouwu", Zouwu::new, MobCategory.CREATURE, 1.4f, 1.38f);
    public static final EntityType<Runespoor> RUNESPOOR = type("runespoor", Runespoor::new, MobCategory.CREATURE, .88f, .81f);
    public static final EntityType<Graphorn> GRAPHORN = type("graphorn", Graphorn::new, MobCategory.CREATURE, 1.7f, 1.65f);
    // Both survival kits and authored scenarios use a dedicated entity, never a world block.
    public static final EntityType<ValeBoulder> BOULDER = type("vale_quest_boulder", ValeBoulder::new, MobCategory.MISC, .94f, .9f);
    public static final Item ZOUWU_EGG = egg("zouwu", ZOUWU), RUNESPOOR_EGG = egg("runespoor", RUNESPOOR), GRAPHORN_EGG = egg("graphorn", GRAPHORN);
    public static final Item BOULDER_KIT = boulderKit();
    private static Item boulderKit() {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id("vale_quest_boulder"));
        return Registry.register(BuiltInRegistries.ITEM,key,new Item(new Item.Properties().setId(key)) {
            @Override public InteractionResult useOn(UseOnContext context) {
                return ValeBoulder.deploy(context);
            }
        });
    }
    private static <T extends Entity> EntityType<T> type(String id, EntityType.EntityFactory<T> factory, MobCategory category, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, category).sized(w,h).clientTrackingRange(8).updateInterval(1).noLootTable().build(key));
    }
    private static Item egg(String id, EntityType<?> type) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id + "_spawn_egg"));
        return Registry.register(BuiltInRegistries.ITEM,key,new SpawnEggItem(new Item.Properties().setId(key).component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type,new CompoundTag()))));
    }
    public static void init() {
        FabricDefaultAttributeRegistry.register(ZOUWU, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,32).add(Attributes.MOVEMENT_SPEED,.30));
        FabricDefaultAttributeRegistry.register(RUNESPOOR, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,14).add(Attributes.MOVEMENT_SPEED,.15));
        FabricDefaultAttributeRegistry.register(GRAPHORN, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,56).add(Attributes.MOVEMENT_SPEED,.17).add(Attributes.KNOCKBACK_RESISTANCE,.9));
    }
}
