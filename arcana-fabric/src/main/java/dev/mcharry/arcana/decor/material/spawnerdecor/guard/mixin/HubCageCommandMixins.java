package dev.mcharry.arcana.decor.material.spawnerdecor.guard.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.mcharry.arcana.decor.material.spawnerdecor.guard.HubCageGuard;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.commands.CloneCommands;
import net.minecraft.server.commands.FillCommand;
import net.minecraft.server.commands.SetBlockCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

final class HubCageCommandMixins {
    private HubCageCommandMixins() {}

    @Mixin(BlockInput.class)
    public interface InputTag {
        @Accessor("tag") CompoundTag arcana$inputTag();
    }

    @Mixin(BlockInput.class)
    static abstract class BlockPlacement {
        @Inject(method = "place", at = @At("HEAD"), cancellable = true, allow = 1)
        private void arcana$routeCage(ServerLevel level, BlockPos pos, int flags, CallbackInfoReturnable<Boolean> cir) {
            var original = (BlockInput) (Object) this;
            if (!HubCageGuard.isHub(level) || !HubCageGuard.isCage(original.getState())) return;
            // Use native placement with the new state and a fresh typed tag together; never let the
            // original tag load onto an existing BE, even if a lower-level state write was refused.
            cir.setReturnValue(HubCageGuard.isAuthoredOwl(pos, original.getState(), ((InputTag) original).arcana$inputTag())
                    && HubCageGuard.typedOwl().place(level, pos, flags));
        }
    }

    @Mixin(SetBlockCommand.class)
    static abstract class SetBlockPreflight {
        @Inject(method = "setBlock", at = @At("HEAD"), allow = 1)
        private static void arcana$beforeDestroy(CommandSourceStack source, BlockPos pos, BlockInput input,
                                                 @Coerce Object mode, Predicate<BlockInWorld> predicate, boolean strict,
                                                 CallbackInfoReturnable<Integer> cir) throws CommandSyntaxException {
            if (HubCageGuard.isHub(source.getLevel()) && HubCageGuard.isCage(input.getState())
                    && !HubCageGuard.isAuthoredOwl(pos, input.getState(), ((InputTag) input).arcana$inputTag())) {
                throw HubCageGuard.denied();
            }
        }
    }

    @Mixin(FillCommand.class)
    static abstract class FillPreflight {
        @Inject(method = "fillBlocks", at = @At("HEAD"), allow = 1)
        private static void arcana$beforeAffectors(CommandSourceStack source, BoundingBox box, BlockInput input,
                                                   @Coerce Object mode, Predicate<BlockInWorld> predicate, boolean strict,
                                                   CallbackInfoReturnable<Integer> cir) throws CommandSyntaxException {
            // A single authored point is not a bulk-fill recipe. The filter argument is untouched.
            if (HubCageGuard.isHub(source.getLevel()) && HubCageGuard.isCage(input.getState())) throw HubCageGuard.denied();
        }
    }

    @Mixin(CloneCommands.class)
    static abstract class ClonePreflight {
        @WrapOperation(method = "clone", at = @At(value = "INVOKE", target = "Ljava/util/function/Predicate;test(Ljava/lang/Object;)Z"),
                allow = 1)
        private static boolean arcana$rejectSelectedCage(Predicate<?> filter, Object candidate, Operation<Boolean> original,
                                                         @Local(index = 14) ServerLevel destination) throws CommandSyntaxException {
            // 26.3 local 14 is toDimension. This is the only predicate site, before the selected
            // records are used for ANY source MOVE removal, destination barriers or copied ticks.
            boolean selected = original.call(filter, candidate);
            if (selected && HubCageGuard.isHub(destination) && HubCageGuard.isCage(((BlockInWorld) candidate).getState())) {
                throw HubCageGuard.denied();
            }
            return selected;
        }
    }

    @Mixin(StructureTemplate.class)
    static abstract class TemplatePreflight {
        @Inject(method = "placeInWorld", at = @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 0),
                cancellable = true, allow = 1)
        private void arcana$beforePlacement(ServerLevelAccessor level, BlockPos pos, BlockPos pivot,
                                             StructurePlaceSettings settings, RandomSource random, int flags,
                                             CallbackInfoReturnable<Boolean> cir,
                                             @Local(index = 18) List<StructureTemplate.StructureBlockInfo> processed) {
            if (!HubCageGuard.isHub(level.getLevel())) return;
            var bounds = settings.getBoundingBox();
            // 26.3 local 18 is the final processed list. Check the same bounding box the native
            // placement loop uses, once, before its first barrier or entity write.
            for (var info : processed) {
                if ((bounds == null || bounds.isInside(info.pos()))
                        && (HubCageGuard.isCage(info.state()) || HubCageGuard.isCageTag(info.nbt()))) {
                    cir.setReturnValue(false);
                    return;
                }
            }
        }
    }
}
