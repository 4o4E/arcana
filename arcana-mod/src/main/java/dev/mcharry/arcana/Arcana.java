package dev.mcharry.arcana;

import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod("arcana")
public final class Arcana {
    static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("arcana",path); }
    static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("arcana");
    static final net.neoforged.neoforge.registries.DeferredItem<Item> WAND = ITEMS.registerSimpleItem("wand",new Item.Properties().stacksTo(1));
    static final DeferredRegister<SoundEvent> SOUNDS = DeferredRegister.create(Registries.SOUND_EVENT,"arcana");
    static {
        for (String s : new String[]{"cast","curse","impact","clash","focus_crucio","focus_lift","ward","surge","spirit"}) SOUNDS.register("spell."+s,()->SoundEvent.createVariableRangeEvent(id("spell."+s)));
    }
    public Arcana(IEventBus bus) {
        ITEMS.register(bus); SOUNDS.register(bus); bus.addListener(Wire::register);
        var game=NeoForge.EVENT_BUS;
        game.addListener((net.neoforged.neoforge.event.level.BlockEvent.BreakEvent e)->{if(owner(e.getPlayer().getMainHandItem())!=null)e.setCanceled(true);});
        game.addListener((net.neoforged.neoforge.event.entity.player.AttackEntityEvent e)->{if(owner(e.getEntity().getMainHandItem())!=null)e.setCanceled(true);});
        game.addListener((RegisterCommandsEvent e)->Admin.register(e.getDispatcher()));
        game.addListener((ServerTickEvent.Post e)->Battle.of(e.getServer()).tick());
        game.addListener((ServerStoppedEvent e)->Battle.stop(e.getServer()));
        game.addListener((PlayerEvent.PlayerLoggedInEvent e)-> { if(e.getEntity() instanceof ServerPlayer p) Wire.sync(p); });
        game.addListener((PlayerEvent.PlayerRespawnEvent e)-> { if(e.getEntity() instanceof ServerPlayer p) Wire.sync(p); });
        game.addListener((PlayerEvent.PlayerLoggedOutEvent e)-> { if(e.getEntity() instanceof ServerPlayer p) Battle.of(p.server).leave(p); });
        game.addListener((PlayerEvent.PlayerChangedDimensionEvent e)-> { if(e.getEntity() instanceof ServerPlayer p) Battle.of(p.server).leave(p); });
        game.addListener((LivingDeathEvent e)-> { if(e.getEntity() instanceof ServerPlayer p) Battle.of(p.server).leave(p); });
    }
    static ItemStack wand(UUID owner, CompoundTag profile) {
        ItemStack item=new ItemStack(WAND.get()); CompoundTag data=new CompoundTag(); data.putUUID("owner",owner);
        item.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        var style=Catalog.wands.get(profile.getString("style")); if(style!=null) item.set(DataComponents.CUSTOM_MODEL_DATA,new CustomModelData(style.getAsInt()));
        return item;
    }
    static UUID owner(ItemStack item) {
        if(!item.is(WAND.get())) return null;
        var data=item.get(DataComponents.CUSTOM_DATA); if(data==null) return null;
        var tag=data.getUnsafe(); return tag.hasUUID("owner") ? tag.getUUID("owner") : null;
    }
    static void message(ServerPlayer player,String text) { player.displayClientMessage(Component.literal(text),true); }
}
