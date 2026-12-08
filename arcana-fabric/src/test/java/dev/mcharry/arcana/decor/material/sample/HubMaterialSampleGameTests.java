package dev.mcharry.arcana.decor.material.sample;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

public final class HubMaterialSampleGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);

    @GameTest
    public void savedBannerFixturesKeepOriginalBlockEntityAndOnlySelectBlackGradient(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var registries = level.registryAccess();
        var wall = block("red_wall_banner");
        int selected = 0;
        for (var entry : fixtures().getAsJsonArray("banners")) {
            var row = entry.getAsJsonObject();
            var source = savedState(row);
            var payload = TagParser.parseCompoundFully(row.get("entity").getAsString());
            var at = new BlockPos(payload.getIntOr("x", 0), payload.getIntOr("y", 0), payload.getIntOr("z", 0));
            var original = (BannerBlockEntity) BlockEntity.loadStatic(at, source, payload, registries);
            test.assertTrue(original != null, "Real QA banner loaded at " + at);
            boolean isPicked = row.get("selected").getAsBoolean();
            test.assertValueEqual(HubMaterialSamples.isPickedBanner(original.getPatterns()), isPicked, "Exact saved banner selection at " + at);
            if (!isPicked) continue;
            selected++;
            var target = wall.withPropertiesOf(source);
            var facing = source.getValue(WallBannerBlock.FACING);
            test.assertValueEqual(target.getValue(WallBannerBlock.FACING), facing, "Saved facing at " + at);
            var fixturePos = test.absolutePos(POS);
            var supportPos = fixturePos.relative(facing.getOpposite());
            var support = storedState(row.get("support").getAsString());
            // Keep the exact saved upper-door state in this isolated fixture without its other half.
            int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
            level.setBlock(supportPos, support, flags);
            test.assertValueEqual(target.canSurvive(level, fixturePos), source.canSurvive(level, fixturePos), "Same native support rule at " + at);
            level.setBlock(supportPos, Blocks.AIR.defaultBlockState(), flags);
            var converted = (BannerBlockEntity) BlockEntity.loadStatic(at, target, payload, registries);
            test.assertTrue(converted != null && converted.getClass() == BannerBlockEntity.class, "Same native banner class at " + at);
            test.assertValueEqual(converted.getType(), BlockEntityTypes.BANNER, "Same banner registry type at " + at);
            test.assertValueEqual(converted.getBaseColor(), DyeColor.RED, "Saved banner has red base");
            test.assertValueEqual(converted.getPatterns(), original.getPatterns(), "Saved banner layers at " + at);
            var saved = converted.saveWithFullMetadata(registries);
            test.assertValueEqual(saved.getStringOr("id", ""), "minecraft:banner", "Same serialized banner ID");
            test.assertValueEqual(saved.getListOrEmpty("patterns"), payload.getListOrEmpty("patterns"), "Same serialized layers");
        }
        test.assertValueEqual(selected, 4, "One real selected fixture per occupied wall direction");
        test.succeed();
    }

    @GameTest
    public void samePatternedItemPlacesBothFormsAndDropsItsComponents(GameTestHelper test) {
        var standing = block("red_banner");
        var wall = block("red_wall_banner");
        var stack = HubMaterialSamples.patternedRedBanner(test.getLevel().registryAccess());
        test.assertTrue(standing.getClass() == BannerBlock.class && wall.getClass() == WallBannerBlock.class, "Native renderer state classes");
        test.assertTrue(stack.getItem() instanceof BannerItem && standing.asItem() == stack.getItem() && wall.asItem() == stack.getItem(),
            "Standing and wall use the exact same native BannerItem");
        test.assertValueEqual(stack.getMaxStackSize(), 16, "Vanilla banner stack limit");
        test.assertValueEqual(stack.get(DataComponents.COOKING_FUEL), new ItemStack(Items.BANNER.pick(DyeColor.RED)).get(DataComponents.COOKING_FUEL),
            "Vanilla banner fuel");
        test.assertFalse(BuiltInRegistries.ITEM.containsKey(id("red_wall_banner")), "No separate wall item");
        for (var source : Blocks.BANNER.pick(DyeColor.RED).getStateDefinition().getPossibleStates()) {
            var state = standing.withPropertiesOf(source);
            test.assertValueEqual(state.getValue(BannerBlock.ROTATION), source.getValue(BannerBlock.ROTATION), "Native standing rotation");
            assertStateRoundTrip(test, state);
        }
        var name = Component.literal("Hub banner");
        stack.set(DataComponents.CUSTOM_NAME, name);
        var floor = POS;
        var uprightWall = POS.east(2);
        test.setBlock(floor.below(), Blocks.STONE);
        test.setBlock(uprightWall.west(), Blocks.STONE);
        place(test, stack.copy(), floor.below(), Direction.UP);
        place(test, stack.copy(), uprightWall.west(), Direction.EAST);
        test.assertBlockPresent(standing, floor);
        test.assertBlockPresent(wall, uprightWall);
        test.assertBlockProperty(uprightWall, WallBannerBlock.FACING, Direction.EAST);
        var level = test.getLevel();
        for (var pos : List.of(floor, uprightWall)) {
            var at = test.absolutePos(pos);
            var be = (BannerBlockEntity) level.getBlockEntity(at);
            test.assertTrue(be != null && be.getType() == BlockEntityTypes.BANNER, "Native banner entity after placement");
            test.assertValueEqual(be.getCustomName(), name, "Name is applied by the actual block item");
            test.assertValueEqual(be.getPatterns(), stack.get(DataComponents.BANNER_PATTERNS), "Patterns are applied by the actual block item");
            assertPatternedStack(test, be.getItem(), stack);
            var drops = Block.getDrops(test.getBlockState(pos), level, at, be);
            test.assertValueEqual(drops.size(), 1, "One banner drop");
            assertPatternedStack(test, drops.getFirst(), stack);
        }
        test.succeed();
    }

    @GameTest
    public void duplicateRecipeRetainsArcanaIdentityAndDoesNotMatchMixedBanners(GameTestHelper test) {
        var level = test.getLevel();
        var patterned = HubMaterialSamples.patternedRedBanner(level.registryAccess());
        var blank = new ItemStack(patterned.getItem());
        var manager = level.getServer().getRecipeManager();
        var input = CraftingInput.of(2, 1, List.of(patterned, blank));
        var recipe = manager.getRecipeFor(RecipeType.CRAFTING, input, level).orElseThrow().value();
        assertPatternedStack(test, recipe.assemble(input), patterned);
        var vanilla = new ItemStack(Items.BANNER.pick(DyeColor.RED));
        var mixed = CraftingInput.of(2, 1, List.of(patterned, vanilla));
        test.assertTrue(manager.getRecipeFor(RecipeType.CRAFTING, mixed, level).isEmpty(), "No mixed Arcana/vanilla duplicate");
        var vanillaPatterned = vanilla.copy();
        vanillaPatterned.set(DataComponents.BANNER_PATTERNS, patterned.get(DataComponents.BANNER_PATTERNS));
        var vanillaInput = CraftingInput.of(2, 1, List.of(vanillaPatterned, vanilla));
        var original = manager.getRecipeFor(RecipeType.CRAFTING, vanillaInput, level).orElseThrow().value();
        assertPatternedStack(test, original.assemble(vanillaInput), vanillaPatterned);
        test.succeed();
    }

    @GameTest
    public void livingCocoaBeansPlaceGrowAndDropOnNativeAndArcanaJungleWood(GameTestHelper test) {
        var crop = block("cocoa");
        var beans = item("cocoa_beans");
        var original = new ItemStack(Items.COCOA_BEANS);
        var stack = new ItemStack(beans);
        test.assertTrue(crop.getClass() == CocoaBlock.class && crop.asItem() == beans && beans.getClass() == Items.COCOA_BEANS.getClass(),
            "Real native crop and exact bean BlockItem class");
        test.assertFalse(BuiltInRegistries.ITEM.containsKey(id("cocoa")) || stack.has(DataComponents.FOOD), "No fabricated pod item or food effects");
        test.assertValueEqual(stack.get(DataComponents.COMPOSTABLE), original.get(DataComponents.COMPOSTABLE), "Native compostable beans");
        var physical = BuiltInRegistries.BLOCK.getOptional(Identifier.parse("arcana:hub_block/stripped_jungle_log/03ee2cb505be8582")).orElseThrow();
        var level = test.getLevel();
        var dyeInput = CraftingInput.of(1, 1, List.of(stack));
        var dyeRecipe = level.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, dyeInput, level).orElseThrow().value();
        test.assertTrue(dyeRecipe.assemble(dyeInput).is(Items.DYE.pick(DyeColor.BROWN)), "Beans retain their brown dye use");
        var supportPos = POS.west();
        var abs = test.absolutePos(POS);
        for (var support : List.of(Blocks.JUNGLE_LOG, block("jungle_wood"), physical)) {
            test.setBlock(supportPos, support);
            place(test, stack.copy(), supportPos, Direction.EAST);
            test.assertBlockPresent(crop, POS);
            test.assertBlockProperty(POS, CocoaBlock.FACING, Direction.WEST);
            var meal = new ItemStack(Items.BONE_MEAL, 3);
            for (int age = 0; age <= CocoaBlock.MAX_AGE; age++) {
                var state = test.getBlockState(POS);
                test.assertValueEqual(state.getValue(CocoaBlock.AGE), age, "Cocoa grows by one per bonemeal");
                assertDrop(test, state, abs, beans, age == CocoaBlock.MAX_AGE ? 3 : 1);
                test.assertValueEqual(BoneMealItem.growCrop(meal, level, abs), age < CocoaBlock.MAX_AGE, "Native bonemeal age check");
                test.assertBlockProperty(POS, CocoaBlock.FACING, Direction.WEST);
            }
            if (support == physical) {
                var vanilla = Blocks.COCOA.defaultBlockState().setValue(CocoaBlock.FACING, Direction.WEST);
                test.assertFalse(vanilla.canSurvive(level, abs), "Vanilla cocoa is not patched to allow frozen jungle supports");
            }
            test.setBlock(supportPos, Blocks.AIR);
            test.assertBlockPresent(Blocks.AIR, POS);
        }
        test.succeed();
    }

    @GameTest
    public void savedCocoaFixturesRouteUnsupportedSitesToPersistentDecor(GameTestHelper test) {
        var crop = block("cocoa");
        var pottery = block("cocoa_pottery");
        var level = test.getLevel();
        var abs = test.absolutePos(POS);
        for (var entry : fixtures().getAsJsonArray("cocoa")) {
            var row = entry.getAsJsonObject();
            var source = savedState(row);
            var facing = source.getValue(CocoaBlock.FACING);
            var supports = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(row.get("support").getAsString())).orElseThrow();
            var supportPos = POS.relative(facing);
            var label = row.get("position").toString();
            test.setBlock(supportPos, supports);
            var growing = row.get("crop").getAsBoolean();
            test.assertValueEqual(crop.withPropertiesOf(source).canSurvive(level, abs), growing, "Saved facing support at " + label);
            var target = (growing ? crop : pottery).withPropertiesOf(source);
            test.assertTrue(target.canSurvive(level, abs), "Selected replacement can survive at " + label);
            if (!growing) {
                test.setBlock(POS, target);
                if (supports == Blocks.AIR) test.setBlock(supportPos, Blocks.STONE);
                test.setBlock(supportPos, Blocks.AIR);
                test.assertValueEqual(test.getBlockState(POS), target, "Same decoration after neighbor updates at " + label);
                test.assertFalse(BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, abs), "Decoration is not fertilizable");
                assertDrop(test, target, abs, item("cocoa_pottery"), 1);
                test.setBlock(POS, Blocks.AIR);
            }
            test.setBlock(supportPos, Blocks.AIR);
        }
        test.assertFalse(pottery instanceof BonemealableBlock, "Distinct decoration, not a cocoa crop with lenient support");
        for (var source : Blocks.COCOA.getStateDefinition().getPossibleStates()) {
            for (var block : List.of(crop, pottery)) {
                var target = block.withPropertiesOf(source);
                assertStateRoundTrip(test, target);
                test.assertValueEqual(Blocks.COCOA.withPropertiesOf(target), source, "Shared native age and facing product");
                test.assertFalse(Shapes.joinIsNotEmpty(target.getShape(level, abs), source.getShape(level, abs), BooleanOp.NOT_SAME), "Same cocoa outline");
                test.assertFalse(Shapes.joinIsNotEmpty(target.getCollisionShape(level, abs), source.getCollisionShape(level, abs), BooleanOp.NOT_SAME), "Same cocoa collision");
            }
            test.assertFalse(pottery.withPropertiesOf(source).isRandomlyTicking(), "No crop growth ticks in any decorative age");
        }
        test.succeed();
    }

    private static void assertPatternedStack(GameTestHelper test, ItemStack actual, ItemStack expected) {
        test.assertTrue(actual.is(expected.getItem()) && actual.getCount() == 1, "Correct patterned banner item identity");
        test.assertValueEqual(actual.get(DataComponents.BANNER_PATTERNS), expected.get(DataComponents.BANNER_PATTERNS), "Pattern component retained");
        var actualName = actual.get(DataComponents.CUSTOM_NAME);
        var expectedName = expected.get(DataComponents.CUSTOM_NAME);
        if (expectedName == null) {
            test.assertTrue(actualName == null, "Unnamed banner stays unnamed; got " + actualName);
        } else {
            test.assertTrue(expectedName.equals(actualName), "Name component retained; expected " + expectedName + ", got " + actualName);
        }
    }

    private static void assertDrop(GameTestHelper test, BlockState state, BlockPos at, Item item, int count) {
        var drops = Block.getDrops(state, test.getLevel(), at, null);
        test.assertValueEqual(drops.size(), 1, "Exactly one drop stack for " + state);
        test.assertTrue(drops.getFirst().is(item) && drops.getFirst().getCount() == count, "Correct loot for " + state);
    }

    private static void place(GameTestHelper test, ItemStack stack, BlockPos support, Direction face) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        if (face == Direction.UP) player.setXRot(85);
        else player.setYRot(face.getOpposite().toYRot());
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var at = test.absolutePos(support);
        var hit = new BlockHitResult(Vec3.atCenterOf(at).add(face.getStepX() * .5, face.getStepY() * .5, face.getStepZ() * .5), face, at, false);
        test.assertTrue(stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(), "Block item places on " + face);
    }

    private static JsonObject fixtures() {
        var in = Objects.requireNonNull(HubMaterialSampleGameTests.class.getResourceAsStream("/arcana/hub-material-samples/qa-fixtures.json"));
        try (var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static BlockState savedState(JsonObject row) {
        return storedState(row.get("state").getAsString());
    }

    private static BlockState storedState(String text) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
        } catch (CommandSyntaxException error) {
            throw new AssertionError("Invalid saved block-state fixture: " + text, error);
        }
    }

    private static void assertStateRoundTrip(GameTestHelper test, BlockState state) {
        var saved = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
        test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow(), state, "Native state round trip: " + state);
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getOptional(id(path)).orElseThrow();
    }

    private static Item item(String path) {
        return BuiltInRegistries.ITEM.getOptional(id(path)).orElseThrow();
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }
}
