package dev.mcharry.arcana.beast.wood;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.phys.AABB;

public final class WoodBeasts {
    private WoodBeasts() {}
    private static final ResourceKey<Item> FERTILIZER_KEY = ResourceKey.create(Registries.ITEM, Arcana.id("mooncalf_fertilizer"));
    public static final Item FERTILIZER = Registry.register(BuiltInRegistries.ITEM, FERTILIZER_KEY,
            new MooncalfFertilizer(new Item.Properties().setId(FERTILIZER_KEY)));
    public static final EntityType<Niffler> NIFFLER = type("niffler", Niffler::new, .57f, .56f);
    public static final EntityType<Bowtruckle> BOWTRUCKLE = type("bowtruckle", Bowtruckle::new, .35f, .78f);
    public static final EntityType<Puffskein> PUFFSKEIN = type("puffskein", Puffskein::new, .48f, .43f);
    public static final EntityType<Mooncalf> MOONCALF = type("mooncalf", Mooncalf::new, .65f, 1.35f);
    public static final Item NIFFLER_EGG = egg("niffler", NIFFLER), BOWTRUCKLE_EGG = egg("bowtruckle", BOWTRUCKLE),
            PUFFSKEIN_EGG = egg("puffskein", PUFFSKEIN), MOONCALF_EGG = egg("mooncalf", MOONCALF);
    private static <T extends WoodBeast> EntityType<T> type(String name, EntityType.EntityFactory<T> factory, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(name));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, MobCategory.CREATURE)
                .sized(w, h).eyeHeight(h * .82f).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
    }
    private static Item egg(String name, EntityType<?> type) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(name + "_spawn_egg"));
        return Registry.register(BuiltInRegistries.ITEM, key, new SpawnEggItem(new Item.Properties().setId(key)
                .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
    }
    public static void init() {
        for (var type : java.util.List.of(NIFFLER, BOWTRUCKLE, PUFFSKEIN, MOONCALF))
            FabricDefaultAttributeRegistry.register(type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH, type == MOONCALF ? 16 : 10)
                    .add(Attributes.MOVEMENT_SPEED, .25).add(Attributes.FOLLOW_RANGE, 14));
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (!state.is(net.minecraft.tags.BlockTags.LOGS)) return;
            for (var guard : level.getEntitiesOfClass(Bowtruckle.class, new AABB(pos).inflate(8))) guard.hostBroken(player, pos);
        });
    }
}
