package dev.mcharry.arcana.decor.material.surface.mixin;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SnowyBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SnowyBlock.class)
public interface SnowyBlockInvoker {
    @Invoker("<init>")
    static SnowyBlock arcana$create(Block.Properties properties) {
        throw new AssertionError("SnowyBlock constructor invoker was not applied");
    }
}
