package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.mcharry.arcana.Arcana;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.util.Mth;

/** Self-lit surfaces and additive bloom. Both respect the scene's depth buffer. */
final class PatronusRadiance {
    private static final RenderPipeline ADD = pipeline("patronus_bloom",
            new BlendFunction(BlendFactor.SRC_ALPHA, BlendFactor.ONE, BlendFactor.ZERO, BlendFactor.ONE));
    static final RenderType HALO = material("patronus_halo", "patronus_halo");
    static final RenderType CREST = material("patronus_crest", "patronus_crest");
    static final RenderType SHELL = material("patronus_shield", "patronus_shield");

    private PatronusRadiance() {}

    static void init() {
        RenderPipelines.register(ADD);
    }

    private static RenderPipeline pipeline(String name, BlendFunction blend) {
        return RenderPipeline.builder().withLocation(Arcana.id("pipeline/" + name))
                .withVertexShader("core/position_tex_color").withFragmentShader("core/position_tex_color")
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0).withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false)
                .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
                .withColorTargetState(new ColorTargetState(blend)).build();
    }

    private static RenderType material(String name, String texture) {
        var setup = RenderSetup.builder(ADD).withTexture("Sampler0", Arcana.id("textures/entity/" + texture + ".png"));
        return RenderType.create(name, setup.createRenderSetup());
    }

    static int color(int rgb, float alpha) { return Mth.clamp((int) alpha, 0, 255) << 24 | rgb; }

    static void halo(PoseStack.Pose pose, VertexConsumer output, float x, float y, float halfWidth, float halfHeight, int color) {
        vertex(pose, output, x - halfWidth, y - halfHeight, 0, 0, 1, color);
        vertex(pose, output, x + halfWidth, y - halfHeight, 0, 1, 1, color);
        vertex(pose, output, x + halfWidth, y + halfHeight, 0, 1, 0, color);
        vertex(pose, output, x - halfWidth, y + halfHeight, 0, 0, 0, color);
    }

    static void vertex(PoseStack.Pose pose, VertexConsumer output, float x, float y, float z, float u, float v, int color) {
        output.addVertex(pose, x, y, z).setUv(u, v).setColor(color);
    }
}
