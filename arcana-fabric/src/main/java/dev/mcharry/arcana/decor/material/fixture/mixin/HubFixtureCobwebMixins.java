package dev.mcharry.arcana.decor.material.fixture.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import net.minecraft.core.HolderSet;
import net.minecraft.util.SpawnUtil;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Preserve the three vanilla systems that identify cobweb by a singleton instead of a class or tag. */
final class HubFixtureCobwebMixins {
    private static final String IS_BLOCK = "Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z";

    private HubFixtureCobwebMixins() {}

    @Mixin(Tool.class)
    static abstract class ToolRules {
        @WrapOperation(method = {"getMiningSpeed", "isCorrectForDrops"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;is(Lnet/minecraft/core/HolderSet;)Z"))
        private boolean arcana$matchLiteralCobwebRule(BlockState state, HolderSet<Block> blocks, Operation<Boolean> original) {
            return original.call(state, blocks) || (HubMaterialFixtures.isFixtureCobweb(state)
                && blocks instanceof HolderSet.Direct<Block> && blocks.size() == 1
                && blocks.contains(Blocks.COBWEB.builtInRegistryHolder()));
        }
    }

    @Mixin(Spider.class)
    static abstract class SpiderMovement {
        @WrapOperation(method = "makeStuckInBlock", at = @At(value = "INVOKE", target = IS_BLOCK))
        private boolean arcana$ignoreFixtureCobweb(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.COBWEB && HubMaterialFixtures.isFixtureCobweb(state));
        }
    }

    @Mixin(SpawnUtil.Strategy.class)
    interface GolemSpawnSupport {
        // The 26.3 LEGACY_IRON_GOLEM strategy begins by excluding the vanilla cobweb singleton.
        @WrapOperation(method = "lambda$static$0", at = @At(value = "INVOKE", target = IS_BLOCK, ordinal = 0))
        private static boolean arcana$rejectFixtureCobweb(BlockState state, Object expected, Operation<Boolean> original) {
            return original.call(state, expected) || (expected == Blocks.COBWEB && HubMaterialFixtures.isFixtureCobweb(state));
        }
    }
}
