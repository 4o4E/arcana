package dev.mcharry.arcana.beast.classroom;

import dev.mcharry.arcana.Arcana;
import java.util.Comparator;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

public final class ClassroomBeasts {
    private ClassroomBeasts() {}
    private static <T extends ClassroomMob> EntityType<T> mob(String id, EntityType.EntityFactory<T> factory, float w, float h) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id(id));
        return Registry.register(BuiltInRegistries.ENTITY_TYPE,key,EntityType.Builder.of(factory,MobCategory.CREATURE)
                .sized(w,h).clientTrackingRange(9).updateInterval(2).noLootTable().build(key));
    }
    public static final EntityType<ClassroomMob.Occamy> OCCAMY = mob("occamy",ClassroomMob.Occamy::new,.85f,.86f);
    public static final EntityType<ClassroomMob.Pixie> CORNISH_PIXIE = mob("cornish_pixie",ClassroomMob.Pixie::new,.43f,.65f);
    public static final EntityType<ClassroomMob.Swooper> SWOOPING_EVIL = mob("swooping_evil",ClassroomMob.Swooper::new,.68f,.49f);
    public static final EntityType<ClassroomMob.Imp> IMP = mob("imp",ClassroomMob.Imp::new,.46f,.76f);
    private static Item item(String id, java.util.function.Function<Item.Properties,Item> ctor) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id));
        return Registry.register(BuiltInRegistries.ITEM,key,ctor.apply(new Item.Properties().setId(key)));
    }
    private static Item egg(String id,EntityType<?> type) {
        return item(id+"_spawn_egg", p -> new SpawnEggItem(p.component(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type,new CompoundTag()))));
    }
    public static final Item OCCAMY_EGG=egg("occamy",OCCAMY), PIXIE_EGG=egg("cornish_pixie",CORNISH_PIXIE),
            SWOOPER_EGG=egg("swooping_evil",SWOOPING_EVIL), IMP_EGG=egg("imp",IMP);
    public static final Item TEAPOT = item("occamy_bait_teapot", p -> new Item(p.stacksTo(1)) {
        @Override public InteractionResult useOn(UseOnContext ctx) {
            var player=ctx.getPlayer(); if (player==null || !ClassroomMob.ready(player) || ctx.getClickedFace()!=Direction.UP) return InteractionResult.PASS;
            if (!(ctx.getLevel() instanceof ServerLevel l)) return InteractionResult.SUCCESS;
            var pos=ctx.getClickedPos().above();
            var candidate=l.getEntitiesOfClass(ClassroomMob.Occamy.class,new AABB(pos).inflate(7),o -> o.canPossessNow() && o.hasLineOfSight(player))
                    .stream().min(Comparator.comparingDouble(o -> o.distanceToSqr(pos.getX()+.5,pos.getY(),pos.getZ()+.5)));
            if (candidate.isPresent() && candidate.get().bait(player,pos)) return InteractionResult.SUCCESS;
            ClassroomMob.tell(player,"pot_site"); return InteractionResult.SUCCESS;
        }
    });
    public static final Item CAGE=item("pixie_ribbon_cage",p->new Item(p.stacksTo(1))), COCOON=item("swooping_cocoon_glove",p->new Item(p.stacksTo(1))),
            CORD=item("imp_jingle_cord",p->new Item(p.stacksTo(1)));
    public static final Item WISP=item("classroom_wisp_reel",p -> new Item(p.stacksTo(1)) {
        @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (!ClassroomMob.ready(player)) return InteractionResult.PASS;
            if (level instanceof ServerLevel l) {
                boolean sent=l.getEntitiesOfClass(ClassroomMob.Swooper.class,player.getBoundingBox().inflate(8),s->s.available() && s.phase()==1 && s.mine(player) && s.hasLineOfSight(player))
                        .stream().min(Comparator.comparingDouble(s -> s.distanceToSqr(player))).map(s -> s.castWisp(player)).orElse(false);
                if (!sent) ClassroomMob.tell(player,"reel_hint");
            }
            return InteractionResult.SUCCESS;
        }
    });
    public static void init() {
        for(var type : java.util.List.of(OCCAMY,CORNISH_PIXIE,SWOOPING_EVIL,IMP))
            FabricDefaultAttributeRegistry.register(type, Mob.createMobAttributes().add(Attributes.MAX_HEALTH,12).add(Attributes.MOVEMENT_SPEED,.27));
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.SPAWN_EGGS).register(o->{for(var egg:java.util.List.of(OCCAMY_EGG,PIXIE_EGG,SWOOPER_EGG,IMP_EGG)) o.accept(egg);});
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(o->{for(var prop:java.util.List.of(TEAPOT,CAGE,COCOON,WISP,CORD)) o.accept(prop);});
    }
}
