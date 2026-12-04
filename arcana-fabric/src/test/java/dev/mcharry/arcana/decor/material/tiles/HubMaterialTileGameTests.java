package dev.mcharry.arcana.decor.material.tiles;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.GameMasterBlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;

public final class HubMaterialTileGameTests {
    private static final BlockPos CENTER = new BlockPos(2, 1, 2);
    private static final Map<String, String> SAVE_ALIASES = Map.of(
            "chain_command_block", "command_block", "oak_sign", "sign", "oak_wall_sign", "sign",
            "soul_campfire", "campfire", "spawner", "mob_spawner");

    @GameTest
    public void hubMaterialTileExactTypesAndNbt(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        BlockPos pos = test.absolutePos(CENTER);
        test.assertValueEqual(HubMaterialBlockEntities.sources().size(), 18, "Explicit supported tile blocks");
        test.assertValueEqual(HubMaterialBlockEntities.items().size(), 17, "Wall and standing sign share one item");
        for (var entry : HubMaterialBlockEntities.sources().entrySet()) {
            var id = entry.getKey();
            String path = id.getPath().substring("hub_material/".length());
            Block source = entry.getValue();
            Block variant = block(path);
            test.assertTrue(source != variant && source.getClass() == variant.getClass(), "Native block class for " + id);
            test.assertValueEqual(variant.getLootTable(), source.getLootTable(), "Native drops for " + id);
            Item item = variant.asItem();
            Item nativeItem = source.asItem();
            test.assertTrue(item instanceof BlockItem && item != nativeItem && item.getClass() == nativeItem.getClass(),
                    "Fabric registered the matching Arcana BlockItem for " + id);
            test.assertValueEqual(itemDefaults(item), itemDefaults(nativeItem), "Vanilla item components after binding for " + id);
            var oldStates = source.getStateDefinition().getPossibleStates();
            test.assertValueEqual(variant.getStateDefinition().getPossibleStates().size(), oldStates.size(), "State count for " + id);
            test.assertValueEqual(properties(variant.defaultBlockState()), properties(source.defaultBlockState()), "Default properties for " + id);
            for (var oldState : oldStates) {
                BlockState next = variant.withPropertiesOf(oldState);
                test.assertValueEqual(properties(next), properties(oldState), "Native properties for " + id);
                test.assertValueEqual(next.getFluidState(), oldState.getFluidState(), "Fluid state for " + id);
                test.assertValueEqual(next.getLightEmission(), oldState.getLightEmission(), "Light emission for " + id);
                BlockEntity original = ((EntityBlock) source).newBlockEntity(pos, oldState);
                BlockEntity created = ((EntityBlock) variant).newBlockEntity(pos, next);
                test.assertTrue(original != null && created != null, "Both states create a native block entity for " + id);
                var type = original.getType();
                test.assertTrue(created.getType() == type && created.getClass() == original.getClass()
                        && type.isValid(oldState) && type.isValid(next), "Exact vanilla factory/type membership for " + id);
                test.assertTrue(!type.isValid(Blocks.STONE.defaultBlockState()), "Membership is not widened to other blocks");
                if (original instanceof ChestBlockEntity oldChest) {
                    oldChest.setItem(2, new ItemStack(Items.AMETHYST_SHARD, 11));
                    oldChest.setItem(24, new ItemStack(Items.GOLD_INGOT, 6));
                }
                var saved = original.saveWithFullMetadata(registries);
                String expectedId = "minecraft:" + SAVE_ALIASES.getOrDefault(path, path);
                test.assertValueEqual(saved.getStringOr("id", ""), expectedId, "Exact saved ID for " + id);
                test.assertValueEqual(type.onlyOpCanSetNbt(),
                        List.of("minecraft:command_block", "minecraft:lectern", "minecraft:sign", "minecraft:mob_spawner").contains(expectedId),
                        "Same operator-only NBT privilege for " + id);
                BlockEntity loaded = BlockEntity.loadStatic(pos, next, saved, registries);
                test.assertTrue(loaded != null && loaded.getType() == type && loaded.getClass() == created.getClass(), "Original NBT loads for " + id);
                test.assertValueEqual(loaded.saveWithFullMetadata(registries), saved, "Original metadata preserved for " + id);
            }
        }
        test.assertTrue(block("chain_command_block").asItem() instanceof GameMasterBlockItem, "Command block item keeps operator placement guard");
        test.assertTrue(block("oak_sign").asItem() instanceof StandingAndWallBlockItem
                && block("oak_sign").asItem() == block("oak_wall_sign").asItem(), "Standing item places the matching Arcana wall sign");
        System.out.println("ARCANA_HUB_MATERIAL_TILE_NATIVE_NBT_OK");
        test.succeed();
    }

    @GameTest
    public void hubMaterialTileMixedChests(GameTestHelper test) {
        var level = test.getLevel();
        var leftPos = test.absolutePos(CENTER);
        var player = test.makeMockServerPlayerInLevel();
        player.setPos(Vec3.atCenterOf(leftPos));
        for (Block plain : List.of(Blocks.CHEST, Blocks.TRAPPED_CHEST)) {
            Block art = block(BuiltInRegistries.BLOCK.getKey(plain).getPath());
            Block otherKind = art == block("chest") ? Blocks.TRAPPED_CHEST : Blocks.CHEST;
            test.assertTrue(!((ChestBlock) art).chestCanConnectTo(otherKind.defaultBlockState()), "Normal and trapped never mix");
            for (Block copper : Blocks.COPPER_CHEST.asList()) {
                test.assertTrue(!((ChestBlock) art).chestCanConnectTo(copper.defaultBlockState())
                        && !((ChestBlock) copper).chestCanConnectTo(art.defaultBlockState()), "Copper never mixes");
            }
            for (List<Block> pair : List.of(List.of(art, art), List.of(art, plain), List.of(plain, art))) {
                BlockState first = pair.getFirst().defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
                BlockState second = pair.getLast().defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH)
                        .setValue(ChestBlock.TYPE, ChestType.RIGHT);
                BlockPos rightPos = ChestBlock.getConnectedBlockPos(leftPos, first.setValue(ChestBlock.TYPE, ChestType.LEFT));
                level.setBlock(leftPos, first, Block.UPDATE_ALL);
                level.setBlock(rightPos, second, Block.UPDATE_ALL);
                first = level.getBlockState(leftPos);
                second = level.getBlockState(rightPos);
                test.assertValueEqual(first.getValue(ChestBlock.TYPE), ChestType.LEFT, "Neighbor update forms the complementary half");
                var left = (ChestBlockEntity) level.getBlockEntity(leftPos);
                var right = (ChestBlockEntity) level.getBlockEntity(rightPos);
                left.setItem(0, new ItemStack(Items.EMERALD, 3));
                right.setItem(0, new ItemStack(Items.DIAMOND, 7));
                Container fromLeft = ChestBlock.getContainer((ChestBlock) first.getBlock(), first, level, leftPos, false);
                Container fromRight = ChestBlock.getContainer((ChestBlock) second.getBlock(), second, level, rightPos, false);
                test.assertTrue(fromLeft != null && fromRight != null, "Both halves give access to the combined inventory");
                test.assertValueEqual(fromLeft.getContainerSize(), 54, "Chest has both inventories");
                test.assertValueEqual(fromRight.getContainerSize(), 54, "Partner also sees both inventories");
                for (int i : List.of(0, 27)) {
                    test.assertTrue(ItemStack.matches(fromLeft.getItem(i), fromRight.getItem(i)), "Stable native slot order from either half");
                }
                test.assertValueEqual(fromLeft.getItem(0).getCount() + fromLeft.getItem(27).getCount(), 10, "Both sets of items remain intact");
                var provider = first.getMenuProvider(level, leftPos);
                test.assertTrue(provider != null, "Combined menu provider");
                var menu = provider.createMenu(1, player.getInventory(), player);
                test.assertTrue(menu instanceof ChestMenu && ((ChestMenu) menu).getRowCount() == 6 && menu.stillValid(player), "Native double-chest menu");
                test.assertValueEqual(ChestBlockEntity.getOpenCount(level, leftPos), 1, "Menu opens first lid");
                test.assertValueEqual(ChestBlockEntity.getOpenCount(level, rightPos), 1, "Menu opens second lid");
                if (plain == Blocks.TRAPPED_CHEST) {
                    test.assertValueEqual(first.getSignal(level, leftPos, Direction.NORTH), 1, "Trapped first half emits openers signal");
                    test.assertValueEqual(second.getSignal(level, rightPos, Direction.NORTH), 1, "Trapped other half emits openers signal");
                }
                menu.removed(player);
                right.triggerEvent(ChestBlock.EVENT_SET_OPEN_COUNT, 1);
                for (int i = 0; i < 3; i++) ChestBlockEntity.lidAnimateTick(level, rightPos, second, right);
                float fromPartner = ((ChestBlock) first.getBlock()).combine(first, level, leftPos, true)
                        .apply(ChestBlock.opennessCombiner(left)).get(1.0F);
                test.assertTrue(fromPartner > 0.0F, "Lid interpolation includes the partner even across IDs");
                level.setBlock(rightPos.above(), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                test.assertTrue(ChestBlock.getContainer((ChestBlock) first.getBlock(), first, level, leftPos, false) == null,
                        "A blocked partner prevents player menu access");
                var hopperAccess = ChestBlock.getContainer((ChestBlock) first.getBlock(), first, level, leftPos, true);
                test.assertTrue(hopperAccess != null && hopperAccess.getContainerSize() == 54, "Hopper-style access still sees both halves");
                level.setBlock(rightPos.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(rightPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                test.assertValueEqual(level.getBlockState(leftPos).getValue(ChestBlock.TYPE), ChestType.SINGLE, "Breaking the partner splits the chest normally");
                test.assertValueEqual(left.getItem(0).getCount(), 3, "Splitting keeps the surviving half's items");
                level.setBlock(leftPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        System.out.println("ARCANA_HUB_MATERIAL_TILE_CHEST_OK");
        test.succeed();
    }

    @GameTest
    public void hubMaterialTileTextBooksAndWorkstations(GameTestHelper test) {
        var level = test.getLevel();
        var registries = level.registryAccess();
        BlockPos at = test.absolutePos(CENTER);
        var front = new SignText(List.of(Component.literal("Diagon Alley"), Component.empty(), Component.empty(), Component.empty()),
                List.of(Component.literal("Public front"), Component.empty(), Component.empty(), Component.empty()), DyeColor.BLUE, true);
        var back = new SignText(List.of(Component.literal("Hogsmeade"), Component.empty(), Component.empty(), Component.empty()),
                List.of(Component.literal("Public back"), Component.empty(), Component.empty(), Component.empty()), DyeColor.RED, false);
        for (String path : List.of("oak_sign", "oak_wall_sign")) {
            Block variant = block(path);
            Block vanilla = HubMaterialBlockEntities.vanillaSource(variant);
            var original = (SignBlockEntity) ((EntityBlock) vanilla).newBlockEntity(at, vanilla.defaultBlockState());
            original.setLevel(level);
            original.setText(front, SignTextSlot.FRONT);
            original.setText(back, SignTextSlot.BACK);
            original.setWaxed(true);
            var saved = original.saveWithFullMetadata(registries);
            var migrated = (SignBlockEntity) BlockEntity.loadStatic(at, variant.defaultBlockState(), saved, registries);
            test.assertTrue(migrated != null && migrated.isWaxed(), "Waxed state survives " + path);
            test.assertValueEqual(migrated.getText(SignTextSlot.FRONT).getMessages(false).getFirst().getString(), "Diagon Alley", "Front text");
            test.assertValueEqual(migrated.getText(SignTextSlot.BACK).getMessages(false).getFirst().getString(), "Hogsmeade", "Back text");
            test.assertValueEqual(migrated.saveWithFullMetadata(registries), saved, "Filtered text, formatting and wax survive exactly " + path);
        }
        var occupied = Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true);
        var original = (LecternBlockEntity) ((EntityBlock) Blocks.LECTERN).newBlockEntity(at, occupied);
        var content = new WritableBookContent(List.of(Filterable.passThrough("Diagon Alley arrivals"),
                Filterable.passThrough("Hogsmeade departures")));
        var book = new ItemStack(Items.WRITABLE_BOOK);
        book.set(DataComponents.WRITABLE_BOOK_CONTENT, content);
        original.setBook(book);
        var saved = original.saveWithFullMetadata(registries);
        saved.putInt("Page", 1); // A previously opened second page, valid for this two-page book.
        var lecternState = block("lectern").withPropertiesOf(occupied);
        var migrated = (LecternBlockEntity) BlockEntity.loadStatic(at, lecternState, saved, registries);
        test.assertTrue(migrated != null && migrated.getBook().is(Items.WRITABLE_BOOK), "Native lectern book persists");
        test.assertValueEqual(migrated.getBook().get(DataComponents.WRITABLE_BOOK_CONTENT), content, "Both original pages persist");
        test.assertValueEqual(migrated.getPage(), 1, "Previously selected page persists");
        test.assertValueEqual(migrated.saveWithFullMetadata(registries), saved, "Lectern payload preserved exactly");
        for (String path : List.of("lectern", "brewing_stand")) {
            Block variant = block(path);
            Block vanilla = HubMaterialBlockEntities.vanillaSource(variant);
            var expected = PoiTypes.forState(vanilla.defaultBlockState());
            for (BlockState state : variant.getStateDefinition().getPossibleStates()) {
                test.assertTrue(PoiTypes.hasPoi(state) && expected.isPresent() && expected.get().value().is(state), "Native workstation membership for " + path);
                test.assertValueEqual(PoiTypes.forState(state), expected, "Same profession and POI holder for " + path);
            }
        }
        var command = (CommandBlockEntity) ((EntityBlock) block("chain_command_block"))
                .newBlockEntity(at, block("chain_command_block").defaultBlockState());
        test.assertTrue(command != null && command.getMode() == CommandBlockEntity.Mode.SEQUENCE, "Native chain command mode");
        System.out.println("ARCANA_HUB_MATERIAL_TILE_TEXT_OK");
        test.succeed();
    }

    @GameTest
    public void hubMaterialTileNativeMenusKeepDistanceGuard(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos at = test.absolutePos(CENTER);
        var player = test.makeMockServerPlayerInLevel();
        for (String path : List.of("beacon", "enchanting_table")) {
            BlockState state = block(path).defaultBlockState();
            level.setBlock(at, state, Block.UPDATE_ALL);
            player.setPos(Vec3.atCenterOf(at));
            var provider = state.getMenuProvider(level, at);
            test.assertTrue(provider != null, "Native menu provider for " + path);
            var menu = provider.createMenu(1, player.getInventory(), player);
            test.assertTrue(menu != null && menu.stillValid(player), "The native block identity check accepts the local variant for " + path);
            player.setPos(Vec3.atCenterOf(at.east(20)));
            test.assertTrue(!menu.stillValid(player), "The native distance check remains in force for " + path);
            level.setBlock(at, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        System.out.println("ARCANA_HUB_MATERIAL_TILE_MENUS_OK");
        test.succeed();
    }

    @GameTest(maxTicks = 450)
    public void hubMaterialTileMachinesTickAndTransfer(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos hopperPos = new BlockPos(1, 1, 1);
        BlockPos chestPos = hopperPos.east();
        BlockPos dropperPos = new BlockPos(1, 1, 2);
        BlockPos barrelPos = dropperPos.east();
        BlockPos furnacePos = new BlockPos(1, 1, 3);
        BlockPos dispenserPos = new BlockPos(3, 1, 3);
        BlockPos brewingPos = new BlockPos(3, 1, 1);
        test.setBlock(chestPos, block("chest"));
        test.setBlock(barrelPos, Blocks.BARREL);
        test.setBlock(hopperPos, block("hopper").defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST));
        test.setBlock(furnacePos, block("furnace"));
        test.setBlock(dispenserPos, block("dispenser").defaultBlockState().setValue(DispenserBlock.FACING, Direction.DOWN));
        test.setBlock(dropperPos, block("dropper").defaultBlockState().setValue(DispenserBlock.FACING, Direction.EAST));
        test.setBlock(brewingPos, block("brewing_stand"));
        var hopper = (Container) level.getBlockEntity(test.absolutePos(hopperPos));
        var chest = (Container) level.getBlockEntity(test.absolutePos(chestPos));
        var barrel = (Container) level.getBlockEntity(test.absolutePos(barrelPos));
        var furnace = (Container) level.getBlockEntity(test.absolutePos(furnacePos));
        var dispenser = (Container) level.getBlockEntity(test.absolutePos(dispenserPos));
        var dropper = (Container) level.getBlockEntity(test.absolutePos(dropperPos));
        var brewing = (Container) level.getBlockEntity(test.absolutePos(brewingPos));
        hopper.setItem(0, new ItemStack(Items.DIAMOND, 2));
        furnace.setItem(0, new ItemStack(Items.RAW_IRON));
        furnace.setItem(1, new ItemStack(Items.COAL));
        dispenser.setItem(0, new ItemStack(Items.ARROW, 2));
        dropper.setItem(0, new ItemStack(Items.GOLD_INGOT, 2));
        brewing.setItem(0, PotionContents.createItemStack(Items.POTION, Potions.WATER));
        brewing.setItem(3, new ItemStack(Items.NETHER_WART));
        brewing.setItem(4, new ItemStack(Items.BLAZE_POWDER));
        test.setBlock(dispenserPos.above(), Blocks.REDSTONE_BLOCK);
        test.setBlock(dropperPos.above(), Blocks.REDSTONE_BLOCK);
        test.runAtTickTime(20, () -> {
            test.assertTrue(chest.getItem(0).is(Items.DIAMOND) && chest.getItem(0).getCount() == 2 && hopper.getItem(0).isEmpty(),
                    "Hopper ticker transferred original inventory to the neighboring Arcana chest");
            test.assertValueEqual(dispenser.getItem(0).getCount(), 1, "Redstone scheduled the native dispenser action");
            test.assertTrue(barrel.getItem(0).is(Items.GOLD_INGOT) && barrel.getItem(0).getCount() == 1 && dropper.getItem(0).getCount() == 1,
                    "Redstone scheduled the native dropper transfer into a vanilla container");
        });
        test.runAtTickTime(225, () -> test.assertTrue(furnace.getItem(2).is(Items.IRON_INGOT), "Native furnace ticker smelted the recipe"));
        test.runAtTickTime(425, () -> {
            test.assertTrue(brewing.getItem(0).getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).is(Potions.AWKWARD),
                    "Native brewing stand ticker used the recipe and fuel");
            System.out.println("ARCANA_HUB_MATERIAL_TILE_MACHINES_OK");
            test.succeed();
        });
    }

    private static Map<String, String> properties(BlockState state) {
        return state.getValues().collect(Collectors.toMap(value -> value.property().getName(), value -> value.valueName(),
                (first, second) -> { throw new IllegalStateException("Duplicate state property"); }, TreeMap::new));
    }

    private static HashSet<TypedDataComponent<?>> itemDefaults(Item item) {
        var result = new HashSet<TypedDataComponent<?>>();
        item.components().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL)
                .forEach(result::add);
        return result;
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path));
    }
}
