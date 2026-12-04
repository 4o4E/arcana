package dev.mcharry.arcana.decor.extension;

import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.material.FluidState;

/** Source-only main: runs real 26.3 registry/block code; does not start Minecraft or open a world. */
public final class HubExtendedBlocksRegression {
    private static final BlockPos HERE = BlockPos.ZERO;
    private static final Set<String> PATHS = Set.of("lime_concrete", "polished_diorite", "acacia_planks", "cut_red_sandstone",
        "jungle_button", "sea_pickle", "acacia_stairs", "sandstone_stairs", "obsidian", "sponge", "wet_sponge", "spruce_planks",
        "cracked_stone_bricks", "red_concrete", "white_terracotta", "oak_planks", "jungle_planks", "diorite", "chiseled_sandstone");

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        // Reproduce the loader's pre-freeze registration point in this dedicated test JVM.
        field(Bootstrap.class, "isBootstrapped").setBoolean(null, true);
        FireBlock.bootStrap();
        require(Items.AIR != null, "vanilla items initialized before extension registration");
        Set<Block> flammable = new HashSet<>();
        HubExtendedBlocks.register(flammable::add);
        BuiltInRegistries.bootStrap();
        require(flammable.equals(Set.of(variant("acacia_planks"), variant("acacia_stairs"), variant("spruce_planks"),
            variant("oak_planks"), variant("jungle_planks"))), "separate flammability registrations");
        for (var item : HubExtendedBlocks.items()) {
            item.getBlock().getStateDefinition().getPossibleStates().forEach(BlockState::initCache);
        }
        testRegistryAndStates();
        testMixedStairs();
        testPickleAndButton();
        testIdentityBranches();
        System.out.println("Hub extension 26.3 regression passed: 19 registrations, 207 native states, mixed stairs, button/pickle mechanics, scoped identity branches");
    }

    private static void testRegistryAndStates() throws Exception {
        try (var stream = HubExtendedBlocksRegression.class.getResourceAsStream("/arcana/hub-extended-map.json");
             var reader = new InputStreamReader(Objects.requireNonNull(stream), StandardCharsets.UTF_8)) {
            var sources = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("sources");
            require(sources.keySet().equals(PATHS.stream().map(p -> "minecraft:" + p).collect(Collectors.toSet())), "source allowlist");
            require(HubExtendedBlocks.sources().size() == PATHS.size() && HubExtendedBlocks.items().size() == PATHS.size(), "registration count");
            int states = 0;
            for (String path : PATHS) {
                var sourceId = Identifier.withDefaultNamespace(path);
                var targetId = id(path);
                var source = BuiltInRegistries.BLOCK.getValue(sourceId);
                var target = variant(path);
                require(sources.get(sourceId.toString()).getAsString().equals(targetId.toString()), "map target " + path);
                require(HubExtendedBlocks.sources().get(targetId) == source && source != target, "registered source " + path);
                require(target.asItem() == BuiltInRegistries.ITEM.getValue(targetId) && HubExtendedBlocks.items().contains(target.asItem()), "registered item " + path);
                require(target.getClass() == source.getClass(), "native implementation " + path);
                require(suffix(source.defaultBlockState()).equals(suffix(target.defaultBlockState())), "default properties " + path);
                require(source.getExplosionResistance() == target.getExplosionResistance(), "explosion resistance " + path);
                var vanillaStates = source.getStateDefinition().getPossibleStates().stream()
                    .collect(Collectors.toMap(HubExtendedBlocksRegression::suffix, state -> state));
                var actualStates = target.getStateDefinition().getPossibleStates();
                int expected = switch (path) {
                    case "jungle_button" -> 24;
                    case "sea_pickle" -> 8;
                    case "acacia_stairs", "sandstone_stairs" -> 80;
                    default -> 1;
                };
                require(actualStates.size() == expected && vanillaStates.size() == expected, "full state count " + path);
                for (BlockState actual : actualStates) {
                    var original = vanillaStates.get(suffix(actual));
                    require(original != null && actual.getFluidState() == original.getFluidState(), "state/fluid parity " + actual);
                    require(actual.getLightEmission() == original.getLightEmission(), "light " + actual);
                    require(actual.getPistonPushReaction() == original.getPistonPushReaction(), "piston " + actual);
                    require(actual.getSoundType() == original.getSoundType(), "sounds " + actual);
                    require(actual.ignitedByLava() == original.ignitedByLava(), "lava ignition " + actual);
                    require(actual.requiresCorrectToolForDrops() == original.requiresCorrectToolForDrops(), "harvest class " + actual);
                    require(actual.getDestroySpeed(EmptyBlockGetter.INSTANCE, HERE) == original.getDestroySpeed(EmptyBlockGetter.INSTANCE, HERE), "strength " + actual);
                    require(actual.getShape(EmptyBlockGetter.INSTANCE, HERE).toAabbs().equals(original.getShape(EmptyBlockGetter.INSTANCE, HERE).toAabbs()), "outline " + actual);
                    require(actual.getCollisionShape(EmptyBlockGetter.INSTANCE, HERE).toAabbs().equals(original.getCollisionShape(EmptyBlockGetter.INSTANCE, HERE).toAabbs()), "collision " + actual);
                    for (Direction dir : Direction.values()) {
                        require(actual.getSignal(EmptyBlockGetter.INSTANCE, HERE, dir) == original.getSignal(EmptyBlockGetter.INSTANCE, HERE, dir), "signal " + actual);
                        require(actual.getDirectSignal(EmptyBlockGetter.INSTANCE, HERE, dir) == original.getDirectSignal(EmptyBlockGetter.INSTANCE, HERE, dir), "direct signal " + actual);
                    }
                    for (Rotation rotation : Rotation.values()) {
                        require(suffix(actual.rotate(rotation)).equals(suffix(original.rotate(rotation))), "rotation " + actual);
                    }
                    for (Mirror mirror : Mirror.values()) {
                        require(suffix(actual.mirror(mirror)).equals(suffix(original.mirror(mirror))), "mirror " + actual);
                    }
                }
                states += actualStates.size();
            }
            require(states == 207, "complete state enumeration");
        }
    }

    private static void testMixedStairs() throws Exception {
        var infer = StairBlock.class.getDeclaredMethod("getStairsShape", BlockState.class, BlockGetter.class, BlockPos.class);
        infer.setAccessible(true);
        for (Block arcana : new Block[]{variant("acacia_stairs"), variant("sandstone_stairs")}) {
            for (Block vanilla : new Block[]{Blocks.ACACIA_STAIRS, Blocks.SANDSTONE_STAIRS, Blocks.OAK_STAIRS}) {
                for (boolean swapped : new boolean[]{false, true}) {
                    for (Half half : Half.values()) {
                        for (boolean wet : new boolean[]{false, true}) {
                            var center = (swapped ? vanilla : arcana).defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH)
                                .setValue(StairBlock.HALF, half).setValue(StairBlock.WATERLOGGED, wet);
                            var neighbor = (swapped ? arcana : vanilla).defaultBlockState().setValue(StairBlock.HALF, half);
                            var outer = new Neighbor(Map.of(HERE.north(), neighbor.setValue(StairBlock.FACING, Direction.WEST)));
                            var inner = new Neighbor(Map.of(HERE.south(), neighbor.setValue(StairBlock.FACING, Direction.EAST)));
                            require(infer.invoke(null, center, outer, HERE) == StairsShape.OUTER_LEFT, "outer corner " + center);
                            require(infer.invoke(null, center, inner, HERE) == StairsShape.INNER_RIGHT, "inner corner " + center);
                        }
                    }
                }
            }
        }
    }

    private static void testPickleAndButton() throws Exception {
        var button = variant("jungle_button");
        require(field(ButtonBlock.class, "ticksToStayPressed").getInt(button) == 30, "jungle button 30 ticks");
        require(field(ButtonBlock.class, "type").get(button) == BlockSetType.JUNGLE, "native jungle button sounds/projectiles");
        var pickle = (SeaPickleBlock) variant("sea_pickle");
        var dry = pickle.defaultBlockState().setValue(SeaPickleBlock.WATERLOGGED, false);
        var coral = levelReader(new Neighbor(Map.of(HERE.below(), Blocks.TUBE_CORAL_BLOCK.defaultBlockState())));
        var plain = levelReader(new Neighbor(Map.of(HERE.below(), Blocks.STONE.defaultBlockState())));
        var empty = levelReader(new Neighbor(Map.of()));
        require(dry.canSurvive(plain, HERE) && !dry.canSurvive(empty, HERE), "pickle attachment");
        require(!pickle.isValidBonemealTarget(coral, HERE, dry, BonemealSource.values()[0]), "dry pickle cannot be bonemealed");
        for (int i = 1; i <= SeaPickleBlock.MAX_PICKLES; i++) {
            var state = dry.setValue(SeaPickleBlock.PICKLES, i);
            var wet = state.setValue(SeaPickleBlock.WATERLOGGED, true);
            require(state.getLightEmission() == 0 && wet.getLightEmission() == 3 * i + 3 && wet.getFluidState().isSource(), "pickle water/light " + wet);
            require(!pickle.isValidBonemealTarget(plain, HERE, wet, BonemealSource.values()[0]), "non-coral blocks cannot grow pickle offspring");
        }
    }

    private static void testIdentityBranches() {
        var pickle = variant("sea_pickle");
        require(HubExtendedBlocks.pickleChild(pickle) == pickle && HubExtendedBlocks.pickleChild(Blocks.SEA_PICKLE) == Blocks.SEA_PICKLE, "pickle offspring stay in the parent family");
        var dry = variant("sponge");
        var wet = variant("wet_sponge");
        require(HubExtendedBlocks.absorbedSponge(dry) == wet && HubExtendedBlocks.evaporatedSponge(wet) == dry, "Arcana sponge pair identity");
        require(HubExtendedBlocks.absorbedSponge(Blocks.SPONGE) == Blocks.WET_SPONGE && HubExtendedBlocks.evaporatedSponge(Blocks.WET_SPONGE) == Blocks.SPONGE, "vanilla sponge pair identity");
        var stack = new ItemStack(Holder.direct(wet.asItem()), 1);
        require(HubExtendedBlocks.matchesFurnaceInput(stack, Items.WET_SPONGE) && !HubExtendedBlocks.matchesFurnaceInput(stack, Items.BUCKET), "wet sponge furnace-only equivalence");
        require(HubExtendedBlocks.matchesFurnaceInput(new ItemStack(Holder.direct(Items.WET_SPONGE), 1), Items.WET_SPONGE), "vanilla wet sponge furnace equivalence");
        require(HubExtendedBlocks.matchesCrystalBase(variant("obsidian").defaultBlockState(), Blocks.OBSIDIAN), "Arcana obsidian crystal base");
        require(HubExtendedBlocks.matchesCrystalBase(Blocks.OBSIDIAN.defaultBlockState(), Blocks.OBSIDIAN), "vanilla obsidian crystal base");
        require(!HubExtendedBlocks.matchesCrystalBase(Blocks.CRYING_OBSIDIAN.defaultBlockState(), Blocks.OBSIDIAN), "crying obsidian not a crystal base");
        require(!HubExtendedBlocks.matchesCrystalBase(variant("obsidian").defaultBlockState(), Blocks.BEDROCK), "obsidian does not extend unrelated predicates");
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static String suffix(BlockState state) {
        String serialized = BlockStateParser.serialize(state);
        int bracket = serialized.indexOf('[');
        return bracket < 0 ? "" : serialized.substring(bracket);
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_extended/" + path);
    }

    private static Block variant(String path) {
        return BuiltInRegistries.BLOCK.getValue(id(path));
    }

    private static void require(boolean passed, String description) {
        if (!passed) throw new AssertionError(description);
    }

    private static LevelReader levelReader(Neighbor level) {
        return (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getBlockState" -> level.getBlockState((BlockPos) args[0]);
                case "getFluidState" -> level.getFluidState((BlockPos) args[0]);
                default -> throw new AssertionError("Unexpected read: " + method);
            });
    }

    private record Neighbor(Map<BlockPos, BlockState> blocks) implements BlockGetter {
        @Override public BlockState getBlockState(BlockPos p) { return blocks.getOrDefault(p, Blocks.AIR.defaultBlockState()); }
        @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
        @Override public BlockEntity getBlockEntity(BlockPos p) { return null; }
        @Override public int getHeight() { return 384; }
        @Override public int getMinY() { return -64; }
    }
}
