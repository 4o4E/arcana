package dev.mcharry.arcana.client;

public interface AvatarMotionState {
    SpellMotionCatalog.Pose arcana$pose();
    void arcana$setPose(SpellMotionCatalog.Pose pose);

    SpellMotionCatalog.AvatarPose arcana$thirdPose();
    void arcana$setThirdPose(SpellMotionCatalog.AvatarPose pose);

    float arcana$broomRenderY();
    void arcana$setBroomRenderY(float y);
}
