package dev.mcharry.arcana.decor.extension.mixin;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import net.minecraft.world.item.EndCrystalItem;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(EndCrystalItem.class)
abstract class HubCrystalBaseMixin {
    // The Nether frame uses a data tag; only the exact crystal obsidian test needs a hook.
    @Redirect(method = "useOn", slice = @Slice(from = @At(value = "FIELD", opcode = 178,
        target = "Lnet/minecraft/world/level/block/Blocks;OBSIDIAN:Lnet/minecraft/world/level/block/Block;")),
        at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean arcana$isCrystalBase(BlockState state, Object expected) {
        return HubExtendedBlocks.matchesCrystalBase(state, expected);
    }
}
