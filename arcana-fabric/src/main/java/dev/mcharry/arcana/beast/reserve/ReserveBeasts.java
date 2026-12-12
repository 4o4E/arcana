package dev.mcharry.arcana.beast.reserve;

import dev.mcharry.arcana.Arcana;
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
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

public final class ReserveBeasts {
    private ReserveBeasts() {}
    public enum Kind { ACROMANTULA, FIRE_CRAB, BLAST_ENDED_SKEWT, ERUMPENT }
    public static final EntityType<ReserveBeast> ACROMANTULA = beast("acromantula", Kind.ACROMANTULA, 1.9f, 1.16f);
    public static final EntityType<ReserveBeast> FIRE_CRAB = beast("fire_crab", Kind.FIRE_CRAB, 1.23f, .86f);
    public static final EntityType<ReserveBeast> BLAST_ENDED_SKREWT = beast("blast_ended_skrewt", Kind.BLAST_ENDED_SKEWT, 1.06f, .87f);
    public static final EntityType<ReserveBeast> ERUMPENT = beast("erumpent", Kind.ERUMPENT, 1.52f, 1.63f);

    // Deliberately not tags: even data packs cannot turn ordinary blocks into targets.
    public static final Block BEACON = prop("reserve_beacon", true);
    public static final Block CRAG = prop("reserve_crag", false);
    private static EntityType<ReserveBeast> beast(String name, Kind kind, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(name));
        var type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.<ReserveBeast>of(
                (t,l) -> new ReserveBeast(t,l,kind), MobCategory.CREATURE).sized(w,h).clientTrackingRange(8).updateInterval(2).noLootTable().build(key));
        var eggKey = ResourceKey.create(Registries.ITEM, Arcana.id(name + "_spawn_egg"));
        var egg = Registry.register(BuiltInRegistries.ITEM, eggKey, new SpawnEggItem(new Item.Properties().setId(eggKey)
                .component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, new CompoundTag()))));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(out -> out.accept(egg));
        return type;
    }
    private static Block prop(String name, boolean lamp) {
        var key = ResourceKey.create(Registries.BLOCK, Arcana.id(name));
        var props = BlockBehaviour.Properties.of().setId(key).strength(1.5f);
        var block = Registry.register(BuiltInRegistries.BLOCK, key, lamp ? new Beacon(props.lightLevel(s -> s.getValue(BlockStateProperties.LIT) ? 12 : 0)) : new Block(props));
        var itemKey = ResourceKey.create(Registries.ITEM, Arcana.id(name));
        var item = Registry.register(BuiltInRegistries.ITEM, itemKey, new BlockItem(block,new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(out -> out.accept(item));
        return block;
    }
    private static final class Beacon extends Block {
        Beacon(BlockBehaviour.Properties props) { super(props); registerDefaultState(defaultBlockState().setValue(BlockStateProperties.LIT,false)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) { builder.add(BlockStateProperties.LIT); }
    }
    public static void init() {
        for (var t : java.util.List.of(ACROMANTULA,FIRE_CRAB,BLAST_ENDED_SKREWT,ERUMPENT))
            FabricDefaultAttributeRegistry.register(t, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,t == ERUMPENT ? 40 : t == ACROMANTULA ? 30 : 18)
                    .add(Attributes.MOVEMENT_SPEED,.20).add(Attributes.KNOCKBACK_RESISTANCE,t == ERUMPENT ? .85 : .25));
    }
}
