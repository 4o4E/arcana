package dev.mcharry.arcana.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.mcharry.arcana.client.effect.StoneMaterial;
import dev.mcharry.arcana.client.effect.StoneMesh;
import dev.mcharry.arcana.client.effect.StoneRenderState;
import dev.mcharry.arcana.effect.Petrification;
import dev.mcharry.arcana.effect.SoulAppearance;
import java.util.Map;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.CrossedArmsItemLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

public final class PetrificationRenderMixins {
    @Mixin(EntityRenderState.class)
    static abstract class State implements StoneRenderState {
        @Unique private float arcana$fraction = -1;
        @Unique private float arcana$baseY;
        @Unique private float arcana$soul = -1;

        @Override public float arcana$stoneFraction() { return arcana$fraction; }
        @Override public void arcana$stoneFraction(float fraction) { arcana$fraction = fraction; }
        @Override public float arcana$feetY() { return arcana$baseY; }
        @Override public void arcana$feetY(float y) { arcana$baseY = y; }
        @Override public float arcana$soulFraction() { return arcana$soul; }
        @Override public void arcana$soulFraction(float fraction) { arcana$soul = fraction; }
    }

    @Mixin(EntityRenderer.class)
    static abstract class Appearance {
        @Inject(method = "extractRenderState", at = @At("RETURN"))
        private void arcana$readStone(Entity entity, EntityRenderState state, float delta, CallbackInfo ci) {
            int progress = entity instanceof LivingEntity living ? Petrification.progress(living) : 0;
            float fraction = progress == 0 ? -1 : Math.min(1, (progress - 1 + delta) / Petrification.ANIMATION_TICKS);
            ((StoneRenderState) state).arcana$stoneFraction(fraction);
            int soul = entity instanceof LivingEntity living ? SoulAppearance.phase(living) : 0;
            ((StoneRenderState) state).arcana$soulFraction(soul > 0
                    ? Math.min(1, (soul - 1 + delta) / SoulAppearance.RISE_TICKS) : -1);
        }
    }

    @Mixin(EntityRenderDispatcher.class)
    static abstract class Position {
        @WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
        private void arcana$markFeet(EntityRenderer<?, ?> renderer, EntityRenderState state, PoseStack pose,
                                    SubmitNodeCollector out, CameraRenderState camera, Operation<Void> submit) {
            ((StoneRenderState) state).arcana$feetY(pose.last().pose().m31());
            submit.call(renderer, state, pose, out, camera);
        }
    }

    @Mixin(LivingEntityRenderer.class)
    static abstract class Living {
        @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
                at = @At("RETURN"))
        private void arcana$poseStone(LivingEntity entity, LivingEntityRenderState state, float delta, CallbackInfo ci) {
            if (((StoneRenderState) state).arcana$stoneFraction() >= 0) {
                state.ageInTicks = state.walkAnimationSpeed = 0;
                state.isInvisible = state.isInvisibleToPlayer = false;
            }
        }

        @WrapOperation(method = "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/layers/RenderLayer;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/EntityRenderState;FF)V"))
        private void arcana$hideHeldItem(RenderLayer<?, ?> layer, PoseStack pose, SubmitNodeCollector out,
                int light, EntityRenderState state, float yaw, float pitch, Operation<Void> submit) {
            if (((StoneRenderState) state).arcana$stoneFraction() >= 0
                    && (layer instanceof ItemInHandLayer<?, ?> || layer instanceof CrossedArmsItemLayer<?, ?>)) return;
            submit.call(layer, pose, out, light, state, yaw, pitch);
        }
    }

    @Mixin(SubmitNodeCollection.class)
    static abstract class ModelSubmit {
        @WrapMethod(method = "submitModel")
        private <S> void arcana$stonePass(Model<? super S> model, S state, PoseStack pose, RenderType type,
                int light, int overlay, int tint, UvMapping mapping, int outline, Operation<Void> submit) {
            float stone = state instanceof StoneRenderState surface ? surface.arcana$stoneFraction() : -1;
            if (stone < 1) submit.call(model, state, pose, type, light, overlay, tint, mapping, outline);
            float soul = state instanceof StoneRenderState surface ? surface.arcana$soulFraction() : -1;
            if (stone < 0 && soul < 0) return;

            var setup = (SetupAccess) (Object) ((TypeAccess) (Object) type).arcana$setup();
            Object texture = setup.arcana$textures().get("Sampler0");
            if (texture instanceof TextureAccess binding) {
                if (stone >= 0) {
                    var material = StoneMaterial.forTexture(binding.arcana$location(), setup.arcana$layering(), type.outline().isPresent());
                    submit.call(model, state, pose, material, light, OverlayTexture.NO_OVERLAY, tint, mapping, outline);
                }
                if (soul > 0 && soul < 1 && state instanceof EntityRenderState entity) {
                    float lift = (float) Math.sin(Math.PI * soul);
                    int alpha = (int) (180 * lift);
                    pose.pushPose();
                    try {
                        var matrix = pose.last().pose();
                        matrix.m31(matrix.m31() + lift * Math.max(.45f, entity.boundingBoxHeight * .85f));
                        var ghost = RenderTypes.entityTranslucent(binding.arcana$location(), false);
                        submit.call(model, state, pose, ghost, light, OverlayTexture.NO_OVERLAY,
                                alpha << 24 | 0xc4afff, mapping, 0);
                    } finally {
                        pose.popPose();
                    }
                }
            }
        }
    }

    @Mixin(RenderType.class)
    public interface TypeAccess {
        @Accessor("state") RenderSetup arcana$setup();
    }

    @Mixin(RenderSetup.class)
    public interface SetupAccess {
        @Accessor("textures") Map<String, ?> arcana$textures();
        @Accessor("layeringTransform") LayeringTransform arcana$layering();
    }

    @Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
    public interface TextureAccess {
        @Accessor("location") Identifier arcana$location();
    }

    @Mixin(ModelFeatureRenderer.class)
    static abstract class ModelDraw {
        @WrapOperation(method = "prepareModel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
        private void arcana$clipStone(Model<?> model, PoseStack pose, VertexConsumer vertices, int light,
                int overlay, int tint, Operation<Void> render, ModelFeatureRenderer.Submit<?> submit) {
            if (submit.state() instanceof EntityRenderState entity) {
                var stone = (StoneRenderState) entity;
                float part = stone.arcana$stoneFraction();
                if (part >= 0 && part < 1) {
                    float height = stone.arcana$feetY() - .06f + (entity.boundingBoxHeight * 1.13f + .12f) * part;
                    vertices = new StoneMesh(vertices, height, StoneMaterial.uses(submit.renderType()));
                }
            }
            render.call(model, pose, vertices, light, overlay, tint);
        }
    }
}
