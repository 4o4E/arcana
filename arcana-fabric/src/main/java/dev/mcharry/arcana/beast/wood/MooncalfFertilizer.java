package dev.mcharry.arcana.beast.wood;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.BonemealSource;

/** Two normal growth increments on a greenhouse seedling, preserving branches, moisture and water checks. */
final class MooncalfFertilizer extends Item {
    MooncalfFertilizer(Properties properties) { super(properties); }
    @Override public InteractionResult useOn(UseOnContext context) {
        var level=context.getLevel(); var pos=context.getClickedPos(); var player=context.getPlayer();
        var state=level.getBlockState(pos);
        var id=BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!id.getNamespace().equals(Arcana.MOD_ID) || !id.getPath().endsWith("_crop")
                || !(state.getBlock() instanceof BonemealableBlock crop)
                || !crop.isValidBonemealTarget(level,pos,state,BonemealSource.INTERACTION)) return InteractionResult.PASS;
        if (player==null || !player.isAlive() || !player.mayBuild() || player.isSpectator() || SpellEffects.restrained(player)
                || !level.mayInteract(player,pos)) return InteractionResult.FAIL;
        if (!(level instanceof ServerLevel world)) return InteractionResult.SUCCESS;
        var current=state;
        for (int i=0;i<2 && current.is(state.getBlock()) && crop.isValidBonemealTarget(world,pos,current,BonemealSource.INTERACTION);i++) {
            crop.performBonemeal(world,world.getRandom(),pos,current,BonemealSource.INTERACTION);
            current=world.getBlockState(pos);
        }
        if (current==state) return InteractionResult.FAIL;
        context.getItemInHand().consume(1,player);
        world.sendParticles(ParticleTypes.END_ROD,pos.getX()+.5,pos.getY()+.55,pos.getZ()+.5,9,.22,.23,.22,.015);
        return InteractionResult.SUCCESS;
    }
}
