package dev.mcharry.arcana.client.effect;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.mcharry.arcana.Arcana;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

public final class StoneMaterial {
    private static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.ENTITY_SNIPPET)
            .withLocation(Arcana.id("pipeline/petrified_skin"))
            .withFragmentShader(Arcana.id("core/petrified_skin"))
            .withShaderDefine("PER_FACE_LIGHTING")
            .withBindGroupLayout(BindGroupLayouts.SAMPLER1)
            .withCull(false)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .build();
    private static final Cache<Surface, RenderType> TYPES = CacheBuilder.newBuilder().maximumSize(512).build();

    private StoneMaterial() {}

    public static void init() { RenderPipelines.register(PIPELINE); }

    public static boolean uses(RenderType type) { return type.pipeline() == PIPELINE; }

    public static RenderType forTexture(Identifier texture, LayeringTransform layering, boolean outline) {
        return TYPES.asMap().computeIfAbsent(new Surface(texture, layering, outline), surface -> {
            var setup = RenderSetup.builder(PIPELINE)
                    .withTexture("Sampler0", surface.texture)
                    .useLightmap().useOverlay()
                    .setLayeringTransform(surface.layering);
            if (surface.outline) setup.setOutline(RenderSetup.OutlineProperty.AFFECTS_OUTLINE);
            return RenderType.create("arcana_petrified_skin", setup.createRenderSetup());
        });
    }

    private record Surface(Identifier texture, LayeringTransform layering, boolean outline) {}
}
