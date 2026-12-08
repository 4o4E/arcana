package dev.mcharry.arcana.decor.material.spawnerdecor.guard.mixin;

import dev.mcharry.arcana.decor.material.spawnerdecor.guard.HubCageGuard;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

final class HubCageChunkMixins {
    private HubCageChunkMixins() {}

    @Mixin(LevelChunk.class)
    static abstract class LiveChunk {
        @Inject(method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
                at = @At("HEAD"), cancellable = true, allow = 1)
        private void arcana$rejectCage(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
            if (HubCageGuard.isHub(((LevelChunk) (Object) this).getLevel()) && HubCageGuard.isCage(state)) {
                cir.setReturnValue(null); // Native no-change return; never put a cage into the palette.
            }
        }

        @Inject(method = "runPostLoad", at = @At("HEAD"), allow = 1)
        private void arcana$beforeNativePostLoad(CallbackInfo ci) {
            HubCageGuard.requireClean((LevelChunk) (Object) this);
        }

        @Inject(method = "setLoaded", at = @At("HEAD"), allow = 1)
        private void arcana$beforeActivation(boolean loaded, CallbackInfo ci) {
            // Native ChunkStatusTasks.full calls this before registering BE or block tick containers.
            if (loaded) HubCageGuard.requireClean((LevelChunk) (Object) this);
        }
    }

    @Mixin(WorldGenRegion.class)
    static abstract class GenerationWrites {
        @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
                at = @At("HEAD"), cancellable = true, allow = 1)
        private void arcana$rejectCage(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> cir) {
            if (HubCageGuard.isHub(((WorldGenRegion) (Object) this).getLevel()) && HubCageGuard.isCage(state)) {
                cir.setReturnValue(false);
            }
        }
    }

    @Mixin(SerializableChunkData.class)
    static abstract class FullChunkDiskPayload {
        @Inject(method = "lambda$postLoadChunk$0", at = @At("HEAD"), allow = 1)
        private static void arcana$checkRawTags(List<CompoundTag> entities, ServerLevel level,
                                              List<CompoundTag> blockEntities, LevelChunk chunk, CallbackInfo ci) {
            // FULL saves keep raw tags in this deferred closure, not in the LevelChunk map yet.
            // Check here, before unpacking discards mismatched BEs or the callback adds saved entities.
            if (!HubCageGuard.isHub(level)) return;
            for (var tag : blockEntities) {
                if (HubCageGuard.isCageTag(tag)) {
                    throw HubCageGuard.residual(chunk, BlockEntity.getPosFromTag(chunk.getPos(), tag), "saved spawner BE");
                }
            }
        }
    }
}
