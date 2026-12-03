package dev.mcharry.arcana;

import java.util.ArrayDeque;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/** Camera-facing colored ribbons with a white core. No display entities or particle packets per segment. */
final class Lightning {
    record Trace(Visuals.Beam beam,long tick){}
    static final ArrayDeque<Trace> traces=new ArrayDeque<>();
    static void clear(){traces.clear();}
    static void add(Visuals.Beam beam){var level=Minecraft.getInstance().level;if(level==null)return;while(traces.size()>=144)traces.removeFirst();traces.addLast(new Trace(beam,level.getGameTime()));}
    static void draw(RenderLevelStageEvent e){if(e.getStage()!=RenderLevelStageEvent.Stage.AFTER_PARTICLES||traces.isEmpty())return;var mc=Minecraft.getInstance();if(mc.level==null)return;long tick=mc.level.getGameTime();while(!traces.isEmpty()&&(tick-traces.getFirst().tick>=12||traces.getFirst().tick>tick))traces.removeFirst();if(traces.isEmpty())return;
        var eye=e.getCamera().getPosition();var m=e.getPoseStack().last().pose();RenderSystem.setShader(GameRenderer::getPositionColorShader);RenderSystem.enableDepthTest();RenderSystem.depthMask(false);RenderSystem.disableCull();RenderSystem.enableBlend();RenderSystem.defaultBlendFunc();var v=Tesselator.getInstance().begin(VertexFormat.Mode.QUADS,DefaultVertexFormat.POSITION_COLOR);
        for(var trace:traces){var b=trace.beam;double fade=1-(tick-trace.tick)/12.0;Vec3 from=b.start().subtract(eye),end=b.end().subtract(eye);if(b.shape()==Visuals.Shape.SPARK){for(int j=0;j<7;j++){double a=j*2.4+trace.tick*.7;var off=new Vec3(Math.cos(a),Math.sin(a*.8),Math.sin(a)).scale(.19*fade);ribbon(v,m,from.subtract(off),from.add(off),.027*fade,b.color(),210);}continue;}
            double length=from.distanceTo(end);
            int n=length>=13?Math.min(32,(int)(length*1.5)):length>=5?8:2;
            Vec3 prev=from;
            for(int i=1;i<=n;i++){
                double t=(double)i/n,phase=i*7.1+trace.tick*.83;
                Vec3 next=from.lerp(end,t);
                if(i<n){double amp=(length>=13?.16:.055)*Math.sin(t*Math.PI);next=next.add(Math.cos(phase)*amp,Math.sin(phase*.72)*amp,Math.sin(phase)*amp);}
                double w=(b.shape()==Visuals.Shape.BIND?.045:.033)*fade;
                ribbon(v,m,prev,next,w,b.color(),(int)(85*fade));
                ribbon(v,m,prev,next,w*.42,b.color(),(int)(225*fade));
                ribbon(v,m,prev,next,w*.08,0xffe8d6,(int)(170*fade));
                if(length>=5&&i<n&&i%3==1){Vec3 fork=next.lerp(end,Math.min(.4,.35/length)).add(.075*Math.sin(phase),.07*Math.cos(phase),.06*Math.sin(phase*.6));ribbon(v,m,prev,fork,w*.17,b.color(),(int)(170*fade));}
                prev=next;
            }}
        var mesh=v.build();if(mesh!=null)BufferUploader.drawWithShader(mesh);RenderSystem.disableBlend();RenderSystem.enableCull();RenderSystem.depthMask(true);}
    static void ribbon(BufferBuilder v,Matrix4f m,Vec3 a,Vec3 b,double width,int rgb,int alpha){var side=b.subtract(a).cross(a.lerp(b,.5)).normalize().scale(width);int col=(alpha<<24)|rgb;vertex(v,m,a.add(side),col);vertex(v,m,b.add(side),col);vertex(v,m,b.subtract(side),col);vertex(v,m,a.subtract(side),col);}
    static void vertex(BufferBuilder b,Matrix4f m,Vec3 p,int color){b.addVertex(m,(float)p.x,(float)p.y,(float)p.z).setColor(color);}
}
