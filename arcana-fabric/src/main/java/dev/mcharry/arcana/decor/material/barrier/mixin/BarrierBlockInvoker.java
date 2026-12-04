package dev.mcharry.arcana.decor.material.barrier.mixin;

import net.minecraft.world.level.block.BarrierBlock;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(BarrierBlock.class)
public interface BarrierBlockInvoker {
    // 26.3 declares the constructor protected in the vanilla runtime JAR.
    @Invoker("<init>")
    static BarrierBlock arcana$create(Block.Properties properties) {
        throw new AssertionError("BarrierBlock constructor invoker was not applied");
    }
}
