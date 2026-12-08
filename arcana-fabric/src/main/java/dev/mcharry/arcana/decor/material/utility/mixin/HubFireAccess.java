package dev.mcharry.arcana.decor.material.utility.mixin;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FireBlock.class)
public interface HubFireAccess {
    @Accessor("igniteOdds") Object2IntMap<Block> arcana$getIgniteOdds();
    @Accessor("burnOdds") Object2IntMap<Block> arcana$getBurnOdds();
    @Mutable @Accessor("igniteOdds") void arcana$setIgniteOdds(Object2IntMap<Block> odds);
    @Mutable @Accessor("burnOdds") void arcana$setBurnOdds(Object2IntMap<Block> odds);
}
