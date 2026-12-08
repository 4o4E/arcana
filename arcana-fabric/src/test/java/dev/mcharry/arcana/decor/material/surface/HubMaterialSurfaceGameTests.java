package dev.mcharry.arcana.decor.material.surface;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BarrierBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

public final class HubMaterialSurfaceGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);
    private static final Set<String> IDS = Set.of("bookshelf", "brown_mushroom_block", "chiseled_quartz_block",
        "dead_brain_coral_block", "dead_bubble_coral_block", "dead_fire_coral_block", "dead_horn_coral_block",
        "dead_tube_coral_block", "end_stone", "frosted_ice", "granite", "ice", "melon", "packed_ice",
        "podzol", "polished_granite", "red_mushroom_block", "sea_lantern", "smooth_quartz", "snow");

    @GameTest
    public void exactNativeTypesStatesAndBarrierExclusion(GameTestHelper test) {
        var entries = HubMaterialSurfaces.sources();
        test.assertValueEqual(entries.keySet(), IDS.stream().map(HubMaterialSurfaceGameTests::id).collect(Collectors.toSet()),
            "Exact independently audited surface scope");
        test.assertValueEqual(HubMaterialSurfaces.items().size(), 19, "No fabricated frosted ice item");
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        int count = 0;
        for (var entry : entries.entrySet()) {
            Block from = entry.getValue();
            Block to = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            String label = entry.getKey().toString();
            test.assertTrue(from != to && from.getClass() == to.getClass(), label + " exact native Block class");
            if (from == Blocks.FROSTED_ICE) {
                test.assertValueEqual(to.asItem(), Items.AIR, label + " intentionally itemless");
            } else {
                test.assertTrue(from.asItem() != to.asItem() && HubMaterialSurfaces.items().contains(to.asItem()), label + " distinct item");
                test.assertValueEqual(BuiltInRegistries.ITEM.getKey(to.asItem()), entry.getKey(), label + " item ID");
            }
            test.assertValueEqual(from.defaultBlockState(), from.withPropertiesOf(to.defaultBlockState()), label + " native default");
            test.assertValueEqual(to.getStateDefinition().getPossibleStates().size(), from.getStateDefinition().getPossibleStates().size(),
                label + " legal state count");
            for (var vanilla : from.getStateDefinition().getPossibleStates()) {
                var arcana = to.withPropertiesOf(vanilla);
                test.assertValueEqual(from.withPropertiesOf(arcana), vanilla, label + " native properties");
                var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, arcana).getOrThrow();
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), arcana, label + " native persistence");
                test.assertFalse(Shapes.joinIsNotEmpty(vanilla.getCollisionShape(level, at), arcana.getCollisionShape(level, at),
                    BooleanOp.NOT_SAME), label + " collision");
                test.assertFalse(Shapes.joinIsNotEmpty(vanilla.getShape(level, at), arcana.getShape(level, at),
                    BooleanOp.NOT_SAME), label + " outline");
                test.assertValueEqual(arcana.getRenderShape(), vanilla.getRenderShape(), label + " render shape");
                test.assertValueEqual(arcana.isLightPermeable(), vanilla.isLightPermeable(), label + " light permeability");
                test.assertValueEqual(arcana.getLightDampening(), vanilla.getLightDampening(), label + " light dampening");
                test.assertValueEqual(arcana.getLightEmission(), vanilla.getLightEmission(), label + " light emission");
                test.assertValueEqual(arcana.getFluidState(), vanilla.getFluidState(), label + " fluid state");
                test.assertValueEqual(arcana.isRandomlyTicking(), vanilla.isRandomlyTicking(), label + " random ticks");
                test.assertValueEqual(arcana.getDestroySpeed(level, at), vanilla.getDestroySpeed(level, at), label + " native hardness");
                var blockTags = List.of(BlockTags.MINEABLE_WITH_PICKAXE, BlockTags.MINEABLE_WITH_AXE, BlockTags.MINEABLE_WITH_SHOVEL,
                    BlockTags.ICE, BlockTags.CANNOT_SUPPORT_SNOW_LAYER, BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE,
                    BlockTags.WASHED_AWAY_BY_FLUIDS, BlockTags.SNOW, BlockTags.ENCHANTMENT_POWER_PROVIDER);
                for (var tag : blockTags) test.assertTrue(arcana.is(tag) == vanilla.is(tag), label + " native tag " + tag);
                for (var type : Heightmap.Types.values()) {
                    test.assertValueEqual(type.isOpaque().test(arcana), type.isOpaque().test(vanilla), label + " " + type);
                }
                count++;
            }
        }
        test.assertValueEqual(count, 157, "Full native state product");
        test.assertFalse(entries.containsValue(Blocks.BARRIER), "Particle-only barrier is owned by its separate registrar");
        test.assertFalse(entries.containsValue(Blocks.SNOW_BLOCK), "Snow block is owned by the original 243 only");
        var barrier = Blocks.BARRIER.defaultBlockState();
        test.assertTrue(Blocks.BARRIER instanceof BarrierBlock && barrier.propagatesSkylightDown(), "Vanilla barrier still transmits skylight");
        for (boolean wet : List.of(false, true)) {
            var state = barrier.setValue(BarrierBlock.WATERLOGGED, wet);
            test.assertValueEqual(state.getRenderShape(), RenderShape.INVISIBLE, "Barrier remains invisible, wet=" + wet);
            test.assertValueEqual(!state.getFluidState().isEmpty(), wet, "Barrier retains its native waterlogged state");
        }
        test.succeed();
    }

    @GameTest
    public void podzolKeepsNativeSnowStateAndShovelRules(GameTestHelper test) {
        var node = variant("podzol");
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        level.setBlockAndUpdate(pos, node.defaultBlockState());
        test.assertBlockState(POS, node.defaultBlockState().setValue(SnowyBlock.SNOWY, false));
        for (Block snow : List.of(Blocks.SNOW, variant("snow"))) {
            level.setBlockAndUpdate(pos.above(), snow.defaultBlockState());
            test.assertBlockState(POS, node.defaultBlockState().setValue(SnowyBlock.SNOWY, true));
            level.removeBlock(pos.above(), false);
            test.assertBlockState(POS, node.defaultBlockState().setValue(SnowyBlock.SNOWY, false));
        }
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var shovel = new ItemStack(Items.IRON_SHOVEL);
        player.setItemInHand(InteractionHand.MAIN_HAND, shovel);
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(Direction.UP, 0.5), Direction.UP, pos, false);
        test.assertTrue(shovel.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(),
            "Native shovel accepts podzol through the dirt-path tag");
        test.assertBlockPresent(Blocks.DIRT_PATH, POS);
        test.succeed();
    }

    // The default GameTest barrier roof is included in the native MOTION_BLOCKING heightmap.
    @GameTest(skyAccess = true)
    public void snowStacksAccumulatesAndLosesSupport(GameTestHelper test) {
        var level = test.getLevel();
        var snow = variant("snow");
        var base = test.absolutePos(POS);
        level.setBlockAndUpdate(base.below(), Blocks.STONE.defaultBlockState());
        useItemOn(test, base.below(), Direction.UP, snow);
        for (int layer = 1; layer <= 8; layer++) {
            test.assertValueEqual(level.getBlockState(base), snow.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layer),
                "Native Arcana snow BlockItem stacking, layers=" + layer);
            if (layer < 8) useItemOn(test, base, Direction.UP, snow);
        }
        test.assertTrue(Blocks.SNOW.defaultBlockState().canSurvive(level, base.above()), "Eight Arcana layers support native snow");
        level.setBlockAndUpdate(base, snow.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
        test.setBiome(Biomes.SNOWY_PLAINS);
        float rain = level.getRainLevel(1);
        var rules = level.getGameRules();
        int cap = rules.get(GameRules.MAX_SNOW_ACCUMULATION_HEIGHT);
        try {
            level.setRainLevel(1);
            rules.set(GameRules.MAX_SNOW_ACCUMULATION_HEIGHT, 3, level.getServer());
            test.assertTrue(level.isRaining(), "Precipitation is active in the test dimension");
            var landing = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, base);
            test.assertValueEqual(landing, base, "Native precipitation lands on the tested snow, not a roof");
            test.assertTrue(level.getBiome(landing).value().shouldSnow(level, landing), "Cold biome recognizes existing Arcana snow");

            var vanillaSnow = Blocks.SNOW.defaultBlockState();
            level.setBlockAndUpdate(base, vanillaSnow.setValue(SnowLayerBlock.LAYERS, 2));
            test.tickPrecipitation(POS);
            test.assertValueEqual(level.getBlockState(base), vanillaSnow.setValue(SnowLayerBlock.LAYERS, 3),
                "Vanilla snow accumulates in the same cold column");

            level.setBlockAndUpdate(base, snow.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
            test.tickPrecipitation(POS);
            var three = snow.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3);
            test.assertValueEqual(level.getBlockState(base), three, "Native precipitation accumulates without swapping the Arcana ID");
            test.tickPrecipitation(POS);
            test.assertValueEqual(level.getBlockState(base), three, "Precipitation respects the native layer cap");
        } finally {
            rules.set(GameRules.MAX_SNOW_ACCUMULATION_HEIGHT, cap, level.getServer());
            level.setRainLevel(rain);
        }
        level.removeBlock(base.below(), false);
        test.assertTrue(level.getBlockState(base).isAir(), "Snow disappears when native support is removed");
        for (String path : List.of("ice", "packed_ice")) {
            level.setBlockAndUpdate(base.below(), variant(path).defaultBlockState());
            test.assertFalse(snow.defaultBlockState().canSurvive(level, base), path + " retains the cannot-support-snow tag");
        }
        test.succeed();
    }

    @GameTest
    public void iceSnowAndFrostUseNativeLightTransitions(GameTestHelper test) {
        var level = test.getLevel();
        var meltSnow = POS;
        var meltIce = POS.east();
        var frost = POS.east(2);
        var packed = POS.east(3);
        var places = List.of(meltSnow, meltIce, frost, packed);
        for (var relative : places) {
            test.setBlock(relative.below(), Blocks.GLOWSTONE);
            test.setBlock(relative.above(), Blocks.GLOWSTONE);
        }
        test.setBlock(meltSnow, variant("snow"));
        test.setBlock(meltIce, variant("ice"));
        test.setBlock(frost, variant("frosted_ice"));
        test.setBlock(packed, variant("packed_ice"));
        test.assertTrue(level.getBlockTicks().hasScheduledTick(test.absolutePos(frost), variant("frosted_ice")),
            "Frosted ice schedules its own Arcana registry identity on placement");
        test.startSequence().thenWaitUntil(() -> {
            for (var relative : List.of(meltSnow, meltIce, frost)) test.assertTrue(level.getBrightness(LightLayer.BLOCK, test.absolutePos(relative)) > 11,
                "Wait for adjacent glowstone to propagate light");
        }).thenExecute(() -> {
            test.randomTick(meltSnow);
            test.assertTrue(test.getBlockState(meltSnow).isAir(), "Snow melts to air under block light");
            test.randomTick(meltIce);
            test.assertBlockPresent(Blocks.WATER, meltIce);
            for (int age = 1; age <= 3; age++) {
                test.tickBlock(frost);
                test.assertValueEqual(test.getBlockState(frost), variant("frosted_ice").defaultBlockState().setValue(FrostedIceBlock.AGE, age),
                    "Frost advances its Arcana age under native ticks");
            }
            test.tickBlock(frost);
            test.assertBlockPresent(Blocks.WATER, frost);
            test.randomTick(packed);
            test.assertBlockPresent(variant("packed_ice"), packed);
        }).thenSucceed();
    }

    @GameTest
    public void iceMiningUsesNativeWaterAndSilkTouch(GameTestHelper test) {
        var level = test.getLevel();
        var base = test.absolutePos(POS);
        var ice = variant("ice");
        var player = (net.minecraft.server.level.ServerPlayer) test.makeMockServerPlayer(GameType.SURVIVAL);
        level.setBlockAndUpdate(base.below(), variant("granite").defaultBlockState());
        level.setBlockAndUpdate(base, ice.defaultBlockState());
        var pick = new ItemStack(Items.DIAMOND_PICKAXE);
        player.setItemInHand(InteractionHand.MAIN_HAND, pick);
        test.assertTrue(player.gameMode.destroyBlock(base), "Mine Arcana ice normally");
        test.assertBlockPresent(Blocks.WATER, POS);
        level.setBlockAndUpdate(base, ice.defaultBlockState());
        pick.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH), 1);
        test.assertTrue(player.gameMode.destroyBlock(base), "Mine Arcana ice with Silk Touch");
        test.assertTrue(level.getBlockState(base).isAir(), "Silk Touch leaves no water");
        test.assertItemEntityPresent(ice.asItem(), POS, 1.0);
        test.succeed();
    }

    @GameTest
    public void mushroomFacesRemoveRotateAndMirrorNatively(GameTestHelper test) {
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        var red = variant("red_mushroom_block");
        var brown = variant("brown_mushroom_block");
        level.setBlockAndUpdate(at.west(), Blocks.RED_MUSHROOM_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(at.east(), brown.defaultBlockState());
        useItemOn(test, at.west(), Direction.EAST, red);
        var cap = level.getBlockState(at);
        test.assertTrue(cap.is(red) && !cap.getValue(HugeMushroomBlock.WEST) && cap.getValue(HugeMushroomBlock.EAST),
            "Only the visually corresponding cap culls its adjacent face");
        test.assertFalse(level.getBlockState(at.west()).getValue(HugeMushroomBlock.EAST), "Neighbor receives native face removal");
        level.removeBlock(at.west(), false);
        test.assertFalse(level.getBlockState(at).getValue(HugeMushroomBlock.WEST), "Native cap does not regrow an interior face after removal");
        var vanilla = Blocks.RED_MUSHROOM_BLOCK.withPropertiesOf(cap);
        for (var rotate : Rotation.values()) {
            test.assertValueEqual(Blocks.RED_MUSHROOM_BLOCK.withPropertiesOf(cap.rotate(rotate)), vanilla.rotate(rotate), "Rotation " + rotate);
        }
        for (var mirror : Mirror.values()) {
            test.assertValueEqual(Blocks.RED_MUSHROOM_BLOCK.withPropertiesOf(cap.mirror(mirror)), vanilla.mirror(mirror), "Mirror " + mirror);
        }
        test.succeed();
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }

    private static Block variant(String path) {
        return BuiltInRegistries.BLOCK.getOptional(id(path)).orElseThrow();
    }

    private static void useItemOn(GameTestHelper test, BlockPos pos, Direction face, Block variant) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var stack = new ItemStack(variant.asItem());
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false);
        test.assertTrue(stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(), "Place " + variant);
    }
}
