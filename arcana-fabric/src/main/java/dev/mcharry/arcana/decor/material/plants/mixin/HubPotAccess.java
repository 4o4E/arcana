package dev.mcharry.arcana.decor.material.plants.mixin;

import java.util.Map;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FlowerPotBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FlowerPotBlock.class)
public interface HubPotAccess {
    @Accessor("POTTED_BY_CONTENT")
    static Map<Block, Block> arcana$getPottedByContent() {
        throw new AssertionError();
    }
}
