package dev.mcharry.arcana.beast.sky;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.TypedEntityData;

public final class SkyBeasts {
    private SkyBeasts() {}
    private static final ResourceKey<EntityType<?>> KEY = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("hippogriff"));
    public static final EntityType<Hippogriff> HIPPOGRIFF = Registry.register(BuiltInRegistries.ENTITY_TYPE, KEY,
            EntityType.Builder.of(Hippogriff::new, MobCategory.CREATURE).sized(1.42f, 2.03f).eyeHeight(1.85f)
                    .passengerAttachments(1.34f).clientTrackingRange(12).updateInterval(1).noLootTable().build(KEY));
    private static final ResourceKey<Item> EGG = ResourceKey.create(Registries.ITEM, Arcana.id("hippogriff_spawn_egg"));
    public static final Item HIPPOGRIFF_SPAWN_EGG = Registry.register(BuiltInRegistries.ITEM, EGG,
            new SpawnEggItem(new Item.Properties().setId(EGG).component(DataComponents.ENTITY_DATA,
                    TypedEntityData.<EntityType<?>>of(HIPPOGRIFF, new CompoundTag()))));

    public static void init() {
        FabricDefaultAttributeRegistry.register(HIPPOGRIFF, Hippogriff.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 32).add(Attributes.MOVEMENT_SPEED, .25)
                .add(Attributes.ATTACK_DAMAGE, 4).add(Attributes.STEP_HEIGHT, 1));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(out -> out.accept(HIPPOGRIFF_SPAWN_EGG));
    }
}
