package dev.mcharry.arcana;

import java.util.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class SpellBook extends Screen {
    int page=Wire.mine.getInt("page"),first; String picked="";
    SpellBook(){super(Component.literal("魔杖配置"));}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics graphics,int x,int y,float partialTick) {}
    int left(){return (width-230)/2;} int top(){return (height-164)/2;}
    @Override protected void init(){int x=left(),y=top();addRenderableWidget(Button.builder(Component.literal("‹"),b->turn(-1)).bounds(x+4,y+7,20,16).build());addRenderableWidget(Button.builder(Component.literal("›"),b->turn(1)).bounds(x+206,y+7,20,16).build());}
    void turn(int n){page=Math.floorMod(page+n,Math.max(1,Wire.mine.getInt("pages")));}
    List<Catalog.Spell> learned(){return Catalog.spells.values().stream().filter(sp->Wire.mine.getCompound("skills").getInt(sp.id())>0).toList();}
    @Override public void render(GuiGraphics g,int mx,int my,float dt){int x=left(),y=top();g.fill(x,y,x+230,y+164,0xf0202330);g.fill(x,y,x+230,y+2,0xffc8a46d);g.drawCenteredString(font,"魔杖配置  ·  "+(page+1)+" / "+Wire.mine.getInt("pages"),x+115,y+11,0xfff3dca5);for(int s=0;s<8;s++){int bx=x+5+28*s;g.fill(bx,y+29,bx+25,y+54,0xff414456);String id=Profiles.slot(Wire.mine,page,s);if(id.isEmpty())g.drawCenteredString(font,"·",bx+12,y+37,0xffaea395);else SpellWheel.icon(g,id,bx+4,y+33,17);}
        var skills=learned();for(int i=0;i<12&&first+i<skills.size();i++){var sp=skills.get(first+i);int bx=x+5+i%3*74,by=y+67+i/3*21;g.fill(bx,by,bx+72,by+20,picked.equals(sp.id())?0xff594d40:0xff303443);SpellWheel.icon(g,sp.id(),bx+2,by+2,16);String name=font.plainSubstrByWidth(sp.name(),50);g.drawString(font,name,bx+20,by+6,0xff000000|sp.color(),false);if(mx>=bx&&mx<bx+72&&my>=by&&my<by+20)g.renderTooltip(font,Component.literal(sp.name()+" · "+Wire.mine.getCompound("skills").getInt(sp.id())+" 级"),mx,my);}
        g.drawCenteredString(font,skills.isEmpty()?"尚未获授法术":"选择法术，再点预设槽  ·  右键清空",x+115,y+151,0xffc8c6bf);super.render(g,mx,my,dt);}
    @Override public boolean mouseClicked(double mx,double my,int btn){int x=(int)mx-left()-5,y=(int)my-top();if(x>=0&&x<224&&y>=29&&y<54&&(btn==0||btn==1)){if(btn==1||!picked.isEmpty())Wire.send(Wire.Op.BIND,page,x/28,btn==1?"":picked);return true;}
        if(btn==0&&x>=0&&x<222&&y>=67&&y<151){var skills=learned();int i=first+(y-67)/21*3+x/74;if(i<skills.size())picked=skills.get(i).id();return true;}return super.mouseClicked(mx,my,btn);}
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){if(dy!=0)first=Math.clamp(first+(dy<0?3:-3),0,Math.max(0,(learned().size()-10)/3*3));return true;}
}
