package dev.mcharry.arcana.beast.aerie;

import com.mojang.serialization.Codec;
import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.attachment.v1.*;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;

public final class AerieBeasts {
    private AerieBeasts() {}
    private static final AttachmentType<Boolean> REMEMBRANCE = AttachmentRegistry.<Boolean>create(Arcana.id("aerie_remembrance"), b -> b.persistent(Codec.BOOL).copyOnDeath().syncWith(ByteBufCodecs.BOOL, AttachmentSyncPredicate.targetOnly()));
    public static boolean canSeeThestral(Player p) { return p != null && ((AttachmentTarget)p).getAttachedOrElse(REMEMBRANCE, false); }
    static void remember(Player p) { ((AttachmentTarget)p).setAttached(REMEMBRANCE, true); }
    public enum Kind {
        THESTRAL("thestral", 1.38f, 2.0f, 32), PHOENIX("phoenix", .68f, 1.04f, 18),
        THUNDERBIRD("thunderbird", 1.48f, 1.58f, 40), JOBBERKNOLL("jobberknoll", .34f, .48f, 6);
        public final String id;
        public final EntityType<AerieBeast> type;
        public final Item egg;
        final int health;
        Kind(String id, float w, float h, int health) {
            this.id=id; this.health=health;
            var key=ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
            var builder=EntityType.Builder.<AerieBeast>of((t,l)->new AerieBeast(t,l,this), MobCategory.CREATURE).sized(w,h).clientTrackingRange(12).updateInterval(1).noLootTable();
            if (id.equals("thestral")) builder.passengerAttachments(1.42f);
            if (id.equals("phoenix")) builder.fireImmune();
            type=Registry.register(BuiltInRegistries.ENTITY_TYPE,key,builder.build(key));
            var ik=ResourceKey.create(Registries.ITEM,Arcana.id(id+"_spawn_egg"));
            egg=Registry.register(BuiltInRegistries.ITEM,ik,new SpawnEggItem(new Item.Properties().setId(ik).component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type,new CompoundTag()))));
        }
    }
    public static void init() {
        ThestralCarriage.register();
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((p,level,hand,hit) ->
                AerieBeast.answerAt(p,hand,hit.getBlockPos()));
        for(Kind k:Kind.values()) FabricDefaultAttributeRegistry.register(k.type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,k.health).add(Attributes.MOVEMENT_SPEED,.22).add(Attributes.SAFE_FALL_DISTANCE,20));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(o->{for(Kind k:Kind.values()) o.accept(k.egg);});
    }
}
