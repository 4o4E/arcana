package dev.mcharry.arcana.decor.material.spawnerdecor.guard;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.Set;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerDecorations;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerPreview;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;

public final class HubCageGuard {
    public static final ResourceKey<Level> HUB = ResourceKey.create(Registries.DIMENSION,
            Identifier.parse("minecraft:witchcraft_and_wizardry"));
    private static final BlockPos SORTING_OWL = new BlockPos(4943, 33, 1057);
    private static final SimpleCommandExceptionType CAGE_DENIED = new SimpleCommandExceptionType(
            Component.literal("The Hub does not accept spawner cages. Use typed Arcana decoration."));

    // Exact 26.3 snapshot for this one coordinate (proposal prestate 7b54be6406d06eea…);
    // Only persistent BE metadata (id, xyz, keepPacked and empty components) is omitted.
    private static final String OWL_ENTITY = """
            {id:"minecraft:armor_stand",Invisible:1b,Pose:{RightArm:[30.0f,0.0f,0.0f],LeftArm:[30.0f,0.0f,0.0f]},
             equipment:{mainhand:{id:"arcana:decor/statues/gold_owl",count:1,components:{
               "minecraft:item_model":"arcana:hub/item/custom/statues/gold_owl","minecraft:unbreakable":{},"minecraft:damage":1548}}}}
            """.strip();
    private static final CompoundTag OWL_INGRESS = parse("""
            {MaxNearbyEntities:0s,RequiredPlayerRange:0s,SpawnCount:4s,MaxSpawnDelay:800s,Delay:0s,SpawnRange:4s,MinSpawnDelay:200s,
             SpawnData:{entity:%s},SpawnPotentials:[{data:{entity:%s},weight:1}]}
            """.formatted(OWL_ENTITY, OWL_ENTITY));

    // The older sorting.mcfunction spells the same authored owl with a legacy sword stack.
    private static final String ARCHIVED_OWL_ENTITY = """
            {Pose:{RightArm:[30.0f,0.0f,0.0f],LeftArm:[30.0f,0.0f,0.0f]},id:"minecraft:armor_stand",Invisible:1b,
             HandItems:[{id:"minecraft:diamond_sword",Count:1,tag:{Unbreakable:1,Damage:1548}},{}]}
            """.strip();
    private static final CompoundTag ARCHIVED_OWL_INGRESS = parse("""
            {MaxNearbyEntities:0s,RequiredPlayerRange:0s,SpawnCount:4s,SpawnData:%s,
             MaxSpawnDelay:800s,Delay:0s,SpawnRange:4s,MinSpawnDelay:200s,SpawnPotentials:[{Entity:%s,Weight:1}]}
            """.formatted(ARCHIVED_OWL_ENTITY, ARCHIVED_OWL_ENTITY));
    private static final HubSpawnerPreview OWL = new HubSpawnerPreview(
            Identifier.parse("arcana:decor/statues/gold_owl"),
            Identifier.parse("arcana:hub/item/custom/statues/gold_owl"), 1548);

    private HubCageGuard() {}

    public static boolean isHub(Level level) {
        return level instanceof ServerLevel && HUB.equals(level.dimension());
    }

    public static boolean isCage(BlockState state) {
        return state.is(Blocks.TRIAL_SPAWNER) || HubMaterialBlockEntities.vanillaSource(state.getBlock()) == Blocks.SPAWNER;
    }

    public static CommandSyntaxException denied() {
        return CAGE_DENIED.create();
    }

    public static boolean isAuthoredOwl(BlockPos pos, BlockState state, CompoundTag tag) {
        return SORTING_OWL.equals(pos) && state.is(Blocks.SPAWNER)
                && (OWL_INGRESS.equals(tag) || ARCHIVED_OWL_INGRESS.equals(tag));
    }

    public static BlockInput typedOwl() {
        var payload = new CompoundTag();
        payload.put(HubSpawnerPreview.NBT_KEY, OWL.encode());
        return new BlockInput(HubSpawnerDecorations.block().defaultBlockState(), Set.of(), payload);
    }

    public static boolean isCageTag(CompoundTag tag) {
        if (tag == null) return false;
        return switch (tag.getStringOr("id", "")) {
            case "minecraft:mob_spawner", "mob_spawner", "minecraft:spawner", "spawner", "MobSpawner",
                    "minecraft:trial_spawner", "trial_spawner" -> true;
            default -> false;
        };
    }

    /** No reads through the level, lazy BE promotion, or writes to the rejected chunk. */
    public static void requireClean(LevelChunk chunk) {
        if (!isHub(chunk.getLevel())) return;
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            var section = sections[i];
            if (!section.maybeHas(HubCageGuard::isCage)) continue;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        var state = section.getBlockState(x, y, z);
                        if (isCage(state)) {
                            throw residual(chunk, new BlockPos(chunk.getPos().getMinBlockX() + x,
                                    chunk.getSectionYFromSectionIndex(i) * 16 + y, chunk.getPos().getMinBlockZ() + z), state);
                        }
                    }
                }
            }
        }
        for (var pos : chunk.getBlockEntitiesPos()) {
            var live = chunk.getBlockEntities().get(pos);
            if (live != null && (live.getType() == BlockEntityTypes.MOB_SPAWNER
                    || live.getType() == BlockEntityTypes.TRIAL_SPAWNER)) {
                throw residual(chunk, pos, live.getType());
            }
            if (isCageTag(chunk.getBlockEntityNbt(pos))) throw residual(chunk, pos, "packed spawner BE");
        }
    }

    public static IllegalStateException residual(LevelChunk chunk, BlockPos pos, Object type) {
        return new IllegalStateException("Refusing to activate Hub chunk " + chunk.getPos()
                + ": cage residual at " + pos.toShortString() + " (" + type + "); recover offline");
    }

    private static CompoundTag parse(String text) {
        try {
            return TagParser.parseCompoundFully(text);
        } catch (CommandSyntaxException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}
