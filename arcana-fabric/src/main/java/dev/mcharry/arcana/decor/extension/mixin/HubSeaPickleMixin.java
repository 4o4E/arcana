package dev.mcharry.arcana.decor.extension.mixin;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SeaPickleBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SeaPickleBlock.class)
abstract class HubSeaPickleMixin {
    // Preserve the vanilla coral/water checks, RNG, and parent cluster update.
    // Change only the block used for bonemeal offspring of the Arcana variant.
    @Redirect(method = "performBonemeal", at = @At(value = "FIELD", opcode = 178,
        target = "Lnet/minecraft/world/level/block/Blocks;SEA_PICKLE:Lnet/minecraft/world/level/block/Block;"),
        require = 1, allow = 1)
    private Block arcana$pickleChild() {
        return HubExtendedBlocks.pickleChild((Block) (Object) this);
    }
}
