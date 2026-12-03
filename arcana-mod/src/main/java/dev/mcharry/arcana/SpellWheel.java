package dev.mcharry.arcana;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import static java.lang.Math.*;

final class SpellWheel extends Screen {
    int page=Wire.mine.getInt("page"), hover=-1;
    SpellWheel(){super(Component.literal("法术轮盘"));}
    @Override public boolean isPauseScreen(){return false;}
    int radius(){return min(84,(min(width,height)-30)/2);}
    int sector(double x,double y){x-=width/2;y-=height/2;if(x*x+y*y<pow(radius()*.33,2))return -1;return Math.floorMod((int)floor((atan2(y,x)+PI/2+PI/8)/(PI/4)),8);}
    void choose(int slot){if(slot>=0&&!Profiles.slot(Wire.mine,page,slot).isEmpty())ArcanaClient.selected=slot;if(page!=Wire.mine.getInt("page"))Wire.send(Wire.Op.PAGE,page,0,"");onClose();}
    @Override public boolean keyReleased(int key,int scan,int mods){if(ArcanaClient.wheel.matches(key,scan)){choose(hover);return true;}return super.keyReleased(key,scan,mods);}
    @Override public boolean mouseReleased(double x,double y,int button){if(ArcanaClient.wheel.matchesMouse(button)){choose(sector(x,y));return true;}return super.mouseReleased(x,y,button);}
    @Override public boolean mouseClicked(double x,double y,int button){if(button==0){choose(sector(x,y));return true;}return super.mouseClicked(x,y,button);}
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){int n=Wire.mine.getInt("pages");if(n>1&&dy!=0)page=Math.floorMod(page+(dy<0?1:-1),n);return true;}
    static void ring(GuiGraphics g,int cx,int cy,int s,int inner,int outer,int color){var matrix=g.pose().last().pose();var v=Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP,DefaultVertexFormat.POSITION_COLOR);for(int i=0;i<=12;i++){double a=-PI/2+(s-.5)*PI/4+.018+(PI/4-.036)*i/12;float dx=(float)cos(a),dy=(float)sin(a);v.addVertex(matrix,cx+outer*dx,cy+outer*dy,0).setColor(color);v.addVertex(matrix,cx+inner*dx,cy+inner*dy,0).setColor(color);}BufferUploader.drawWithShader(v.buildOrThrow());}
    @Override public void render(GuiGraphics g,int mx,int my,float pt){int x=width/2,y=height/2,r=radius();hover=sector(mx,my);int h=(int)(r*.37);g.flush();RenderSystem.enableBlend();RenderSystem.defaultBlendFunc();RenderSystem.disableCull();RenderSystem.setShader(GameRenderer::getPositionColorShader);
        for(int i=0;i<8;i++){var sp=Catalog.spells.get(Profiles.slot(Wire.mine,page,i));boolean select=i==hover;int tint=sp==null?0x5e6678:sp.color();ring(g,x,y,i,h,r,select?0xe0353549:0xd51b2030);ring(g,x,y,i,r-2,r,select?0xffffe8ae:0x99000000|tint);}
        RenderSystem.enableCull();RenderSystem.disableBlend();for(int i=0;i<8;i++){double a=-PI/2+i*PI/4;int ix=x+(int)(cos(a)*r*.7),iy=y+(int)(sin(a)*r*.7);var sp=Catalog.spells.get(Profiles.slot(Wire.mine,page,i));if(sp!=null){icon(g,sp.id(),ix-10,iy-10,20);}else g.drawCenteredString(font,"·",ix,iy-4,0xff89919d);}
        var chosen=Catalog.spells.get(Profiles.slot(Wire.mine,page,hover<0?ArcanaClient.selected:hover));
        g.drawCenteredString(font,(page+1)+" / "+Wire.mine.getInt("pages"),x,y-10,0xffffe6a6);
        if(chosen!=null){float scale=Math.min(1f,(2*h-5f)/font.width(chosen.name()));g.pose().pushPose();g.pose().translate(x,y+2,0);g.pose().scale(scale,scale,1);g.drawCenteredString(font,chosen.name(),0,0,0xff000000|chosen.color());g.pose().popPose();}}
    static void icon(GuiGraphics g,String id,int x,int y,int size){g.blit(Arcana.id("textures/item/spells/"+id+".png"),x,y,size,size,0,0,16,16,16,16);}
}
