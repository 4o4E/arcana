package dev.mcharry.arcana;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

@Mod(value="arcana",dist=Dist.CLIENT)
public final class ArcanaClient {
    static KeyMapping mapping(String key,int code){return new KeyMapping("key.arcana."+key,InputConstants.Type.KEYSYM,code,"key.categories.arcana");}
    static final KeyMapping wheel=mapping("wheel",GLFW.GLFW_KEY_R), cast=mapping("cast",GLFW.GLFW_KEY_Z), book=mapping("book",GLFW.GLFW_KEY_B);
    static final KeyMapping[] quick=new KeyMapping[8];
    static {for(int i=0;i<8;i++)quick[i]=mapping("slot"+(i+1),GLFW.GLFW_KEY_UNKNOWN);}
    static int selected;static boolean held;static long heartbeat;
    public ArcanaClient(IEventBus bus){bus.addListener((RegisterKeyMappingsEvent e)->{e.register(wheel);e.register(cast);e.register(book);for(var key:quick)e.register(key);});
        var game=NeoForge.EVENT_BUS;game.addListener(ArcanaClient::tick);game.addListener(ArcanaClient::interact);game.addListener(ArcanaClient::scroll);game.addListener(ArcanaClient::hud);game.addListener(Lightning::draw);
        game.addListener((ClientPlayerNetworkEvent.LoggingOut e)->{held=false;selected=0;Wire.mine=new CompoundTag();Wire.focusing=false;Lightning.clear();});}
    static boolean wand(){var p=Minecraft.getInstance().player;return p!=null&&Arcana.owner(p.getMainHandItem())!=null;}
    static void simple(Wire.Op op){Wire.send(op,Wire.mine.getInt("page"),0,"");}
    static void cast(int slot){Wire.send(Wire.Op.CAST,Wire.mine.getInt("page"),slot,"");}
    static boolean pressed(KeyMapping k){boolean value=false;while(k.consumeClick())value=true;return value;}
    static void tick(ClientTickEvent.Post e){var mc=Minecraft.getInstance();if(mc.player==null)return;
        boolean active=mc.screen==null&&mc.isWindowActive()&&wand();
        boolean r=pressed(wheel),b=pressed(book),z=pressed(cast);
        if(active){if(r)mc.setScreen(new SpellWheel());else if(b)mc.setScreen(new SpellBook());else if(z)cast(selected);}
        for(int i=0;i<8;i++)if(pressed(quick[i])&&active)cast(i);
        boolean down=active&&Wire.focusing&&mc.options.keyUse.isDown();long time=mc.player.tickCount;
        if(down&&(!held||time-heartbeat>=3)){simple(Wire.Op.HOLD);heartbeat=time;}
        if(held&&!down)simple(Wire.Op.RELEASE);held=down;}
    static void interact(InputEvent.InteractionKeyMappingTriggered e){if(!wand())return;var mc=Minecraft.getInstance();if(e.isAttack()){
        e.setCanceled(true);e.setSwingHand(false);if(mc.player.isShiftKeyDown())mc.setScreen(new SpellBook());else simple(Wire.focusing&&mc.options.keyUse.isDown()?Wire.Op.PUSH:Wire.Op.BASIC);
        }else if(e.isUseItem()&&Wire.focusing){e.setCanceled(true);e.setSwingHand(false);}}
    static void scroll(InputEvent.MouseScrollingEvent e){if(wand()&&Wire.mine.getBoolean("dragging")&&e.getScrollDeltaY()!=0){Wire.send(Wire.Op.DEPTH,0,e.getScrollDeltaY()>0?1:-1,"");e.setCanceled(true);}}
    static void hud(RenderGuiEvent.Post e){var mc=Minecraft.getInstance();if(!wand()||mc.options.hideGui||mc.screen!=null)return;GuiGraphics g=e.getGuiGraphics();var p=Wire.mine;int x=g.guiWidth()/2-55;double mana=p.getDouble("mana"),max=Profiles.max(p);g.fill(x,4,x+110,10,0xaf071526);g.fill(x+1,5,x+1+(int)(108*Math.clamp(mana/max,0,1)),9,0xff57aed3);g.drawCenteredString(mc.font,Math.round(mana)+" / "+Math.round(max),x+55,12,0xffcee6ef);
        var spell=Catalog.spells.get(Profiles.slot(p,p.getInt("page"),selected));if(spell!=null)g.drawString(mc.font,cast.getTranslatedKeyMessage().getString()+" · "+spell.name(),6,g.guiHeight()-16,0xff000000|spell.color());}
}
