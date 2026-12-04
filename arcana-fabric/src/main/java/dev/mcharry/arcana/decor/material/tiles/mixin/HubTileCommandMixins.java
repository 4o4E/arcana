package dev.mcharry.arcana.decor.material.tiles.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class HubTileCommandMixins {
    private static final String STATE_IS = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubTileCommandMixins() {}

    @Mixin(CommandBlockEntity.class)
    static class Mode {
        @WrapOperation(method = "getMode", at = @At(value = "INVOKE", target = STATE_IS, ordinal = 2))
        private boolean arcana$keepSequenceMode(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.CHAIN_COMMAND_BLOCK
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(CommandBlock.class)
    static class Sequence {
        @WrapOperation(method = "executeChain", at = @At(value = "INVOKE", target = STATE_IS))
        private static boolean arcana$continueNativeChain(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.CHAIN_COMMAND_BLOCK
                    && HubMaterialBlockEntities.matchesVanilla(state, expected));
        }
    }

    @Mixin(ServerGamePacketListenerImpl.class)
    static class Edit {
        @ModifyExpressionValue(method = "handleSetCommandBlock", at = @At(value = "FIELD",
                target = "Lnet/minecraft/world/level/block/Blocks;CHAIN_COMMAND_BLOCK:Lnet/minecraft/world/level/block/Block;"))
        private Block arcana$preserveMaterialDuringAuthorizedEdit(Block original, @Local BlockState existing) {
            // This runs after the unchanged GameMaster permission and actual CommandBlockEntity checks.
            // Switching to a different command-block mode still selects the vanilla block for that mode.
            return HubMaterialBlockEntities.matchesVanilla(existing, original) ? existing.getBlock() : original;
        }
    }
}
