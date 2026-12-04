package dev.mcharry.arcana.decor.extension.mixin;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SpongeBlock;
import net.minecraft.world.level.block.WetSpongeBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;

final class HubSpongeMixins {
    private HubSpongeMixins() {}

    @Mixin(SpongeBlock.class)
    static abstract class Absorption {
        @Redirect(method = "tryAbsorbWater", at = @At(value = "FIELD", opcode = 178,
            target = "Lnet/minecraft/world/level/block/Blocks;WET_SPONGE:Lnet/minecraft/world/level/block/Block;"),
            require = 1, allow = 1)
        private Block arcana$absorbedSponge() {
            return HubExtendedBlocks.absorbedSponge((Block) (Object) this);
        }
    }

    @Mixin(WetSpongeBlock.class)
    static abstract class Evaporation {
        @Redirect(method = "onPlace", at = @At(value = "FIELD", opcode = 178,
            target = "Lnet/minecraft/world/level/block/Blocks;SPONGE:Lnet/minecraft/world/level/block/Block;"),
            require = 1, allow = 1)
        private Block arcana$evaporatedSponge() {
            return HubExtendedBlocks.evaporatedSponge((Block) (Object) this);
        }
    }

    @Mixin(AbstractFurnaceBlockEntity.class)
    static abstract class Furnace {
        // Only the wet sponge input check; do not intercept the BUCKET predicate.
        @Redirect(method = "burn", slice = @Slice(from = @At(value = "FIELD", opcode = 178,
            target = "Lnet/minecraft/world/item/Items;WET_SPONGE:Lnet/minecraft/world/item/Item;")),
            at = @At(value = "INVOKE", ordinal = 0,
                target = "Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z"), require = 1, allow = 1)
        private static boolean arcana$canFillBucket(ItemStack stack, Object expected) {
            return HubExtendedBlocks.matchesFurnaceInput(stack, expected);
        }
    }
}
