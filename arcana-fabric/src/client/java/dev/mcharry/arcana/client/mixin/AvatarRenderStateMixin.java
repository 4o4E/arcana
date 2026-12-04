package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.AvatarMotionState;
import dev.mcharry.arcana.client.SpellMotionCatalog;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(AvatarRenderState.class)
abstract class AvatarRenderStateMixin implements AvatarMotionState {
    @Unique private SpellMotionCatalog.Pose arcana$motionPose;
    @Unique private SpellMotionCatalog.AvatarPose arcana$thirdMotionPose;
    @Unique private float arcana$broomRenderY;

    @Override
    public SpellMotionCatalog.Pose arcana$pose() { return arcana$motionPose; }

    @Override
    public void arcana$setPose(SpellMotionCatalog.Pose pose) { arcana$motionPose = pose; }

    @Override
    public SpellMotionCatalog.AvatarPose arcana$thirdPose() { return arcana$thirdMotionPose; }

    @Override
    public void arcana$setThirdPose(SpellMotionCatalog.AvatarPose pose) { arcana$thirdMotionPose = pose; }

    @Override
    public float arcana$broomRenderY() { return arcana$broomRenderY; }

    @Override
    public void arcana$setBroomRenderY(float y) { arcana$broomRenderY = y; }
}
