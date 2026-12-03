package dev.mcharry.arcana.preview.director.mixin;

import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "dev.mcharry.arcana.client.SpellWheelScreen", remap = false)
public interface PreviewArcanaStateMixin {
    @Accessor("slots")
    List<String> arcanaPreviewWheelSlots();
}
