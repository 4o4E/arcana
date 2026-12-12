package dev.mcharry.arcana.beast.den;

import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;

/** Training creatures only: no biome spawns, target goals or attack attributes. */
public final class DenBeasts {
    private DenBeasts() {}
    public enum Kind {
        BASILISK("basilisk", 1.55f, 1.42f), DRAGON("dragon", 1.85f, 1.65f), NUNDU("nundu", 1.35f, 1.12f);
        public final String id;
        final float width, height;
        Kind(String id, float width, float height) { this.id=id; this.width=width; this.height=height; }
    }
    public static final EntityType<DenBeast> BASILISK = register(Kind.BASILISK);
    public static final EntityType<DenBeast> DRAGON = register(Kind.DRAGON);
    public static final EntityType<DenBeast> NUNDU = register(Kind.NUNDU);
    private static EntityType<DenBeast> register(Kind k) {
        var key=ResourceKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath("arcana",k.id));
        var type=Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.<DenBeast>of(
                (t,l)->new DenBeast(t,l,k), MobCategory.CREATURE).sized(k.width,k.height).clientTrackingRange(8).noLootTable().build(key));
        var eggKey=ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("arcana",k.id+"_spawn_egg"));
        var egg=Registry.register(BuiltInRegistries.ITEM,eggKey,new SpawnEggItem(new Item.Properties().setId(eggKey)
                .component(DataComponents.ENTITY_DATA,TypedEntityData.<EntityType<?>>of(type,new CompoundTag()))));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(output -> output.accept(egg));
        return type;
    }
    public static void init() {
        for (var type: java.util.List.of(BASILISK,DRAGON,NUNDU))
            FabricDefaultAttributeRegistry.register(type,Mob.createMobAttributes().add(Attributes.MAX_HEALTH,30)
                    .add(Attributes.MOVEMENT_SPEED,0).add(Attributes.KNOCKBACK_RESISTANCE,1));
    }
}
