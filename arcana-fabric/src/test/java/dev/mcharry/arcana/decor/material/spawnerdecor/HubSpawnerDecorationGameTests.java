package dev.mcharry.arcana.decor.material.spawnerdecor;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class HubSpawnerDecorationGameTests {
    private static final BlockPos CENTER = new BlockPos(2, 1, 2);

    @GameTest
    public void hubSpawnerDecorationNative(GameTestHelper test) {
        var block = HubSpawnerDecorations.block();
        var type = HubSpawnerDecorations.blockEntityType();
        var old = Blocks.SPAWNER.defaultBlockState();
        var state = block.defaultBlockState();
        var level = test.getLevel();
        var registries = level.registryAccess();
        var pos = test.absolutePos(CENTER);

        test.setBlock(CENTER, state);
        test.assertTrue(level.getBlockState(pos) == state && state.hasBlockEntity(), "the decoration is a real block state");
        test.assertValueEqual(BuiltInRegistries.BLOCK.getKey(block), HubSpawnerDecorations.ID, "registered block ID");
        test.assertValueEqual(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type), HubSpawnerDecorations.ID, "registered BE ID");
        test.assertTrue(type.isValid(state) && !type.isValid(old) && !BlockEntityTypes.MOB_SPAWNER.isValid(state),
                "new and native spawners do not share a BE type");
        test.assertTrue(state.getTicker(level, type) == null && !state.isRandomlyTicking(), "no ticker or spawn schedule");
        var placed = level.getBlockEntity(pos, type).orElseThrow();
        test.assertTrue(placed.preview().isEmpty(), "blank decoration has no fallback creature");

        var context = CollisionContext.empty();
        var shape = state.getCollisionShape(level, pos, context);
        test.assertTrue(!shape.isEmpty() && equalShape(shape, old.getCollisionShape(level, pos, context)), "exact original collision");
        test.assertTrue(equalShape(state.getShape(level, pos, context), old.getShape(level, pos, context)), "exact selection outline");
        test.assertTrue(equalShape(state.getBlockSupportShape(level, pos), old.getBlockSupportShape(level, pos)), "exact support shape");
        test.assertTrue(equalShape(state.getOcclusionShape(), old.getOcclusionShape()), "exact occlusion shape");
        test.assertValueEqual(state.canOcclude(), old.canOcclude(), "native occlusion behavior");
        test.assertValueEqual(state.getLightDampening(), old.getLightDampening(), "native light dampening");
        test.assertValueEqual(state.getLightEmission(), old.getLightEmission(), "native light emission");

        var profiles = HubSpawnerPreview.auditedProfiles();
        test.assertValueEqual(profiles.size(), 36, "every audited preview profile is exercised");
        for (var profile : profiles) {
            test.assertTrue(BuiltInRegistries.ITEM.getOptional(profile.item()).isPresent(), "missing native preview item " + profile.item());
            var custom = new CompoundTag();
            custom.put(HubSpawnerPreview.NBT_KEY, profile.encode());
            var expected = custom.copy();
            expected.putString("id", HubSpawnerDecorations.ID.toString());
            expected.putInt("x", pos.getX());
            expected.putInt("y", pos.getY());
            expected.putInt("z", pos.getZ());
            expected.put("components", new CompoundTag()); // vanilla BE metadata, never a spawn payload

            var legacyInput = expected.copy();
            var armorStand = new CompoundTag();
            armorStand.putString("id", "minecraft:armor_stand");
            var spawnData = new CompoundTag();
            spawnData.put("entity", armorStand);
            legacyInput.put("SpawnData", spawnData);
            legacyInput.put("SpawnPotentials", new ListTag());
            legacyInput.putShort("Delay", (short) 0);
            legacyInput.putShort("RequiredPlayerRange", (short) 16);
            placed.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registries, legacyInput));

            test.assertValueEqual(placed.preview().orElseThrow(), profile, "placed block entity parsed " + profile.model());
            var saved = placed.saveWithFullMetadata(registries);
            test.assertValueEqual(saved, expected, "exact native disk NBT, with no spawn fields for " + profile.model());
            var reloaded = BlockEntity.loadStatic(pos, state, saved, registries);
            test.assertTrue(reloaded instanceof HubSpawnerDecorationBlockEntity decor && decor.preview().orElseThrow().equals(profile),
                    "native BE reload retained exact preview " + profile.model());
            test.assertValueEqual(reloaded.saveWithFullMetadata(registries), expected, "reload byte types retained for " + profile.model());
            var packet = placed.getUpdatePacket();
            test.assertTrue(packet.getPos().equals(pos) && packet.getType() == type, "preview packet is scoped to the block entity");
            test.assertValueEqual(packet.getTag(), custom, "client receives only preview data for " + profile.model());
        }

        test.runAfterDelay(5, () -> {
            test.assertTrue(level.getBlockEntity(pos, type).orElseThrow() == placed && placed.preview().isPresent(),
                    "preview stayed in its physical block entity after ticks");
            test.assertEntityNotPresent(EntityTypes.ARMOR_STAND);
            test.assertEntityNotPresent(EntityTypes.ITEM_DISPLAY);
            test.assertEntityNotPresent(EntityTypes.BLOCK_DISPLAY);
            test.assertEntityNotPresent(EntityTypes.INTERACTION);
            System.out.println("ARCANA_HUB_SPAWNER_DECOR_NATIVE_BLOCK_OK profiles=" + profiles.size());
            test.succeed();
        });
    }

    @GameTest
    public void typedGoldOwlCanBeRemovedAndRestoredByNativeCommands(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var commands = server.getCommands();
        var source = server.createCommandSourceStack().withLevel(level).withSuppressedOutput();
        var pos = test.absolutePos(CENTER);
        var coordinates = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        var profile = HubSpawnerPreview.auditedProfiles().stream()
                .filter(preview -> preview.item().toString().equals("arcana:decor/statues/gold_owl"))
                .findFirst().orElseThrow();
        test.assertValueEqual(profile.damage(), 1548, "Authored sorting-scene owl damage");
        var payload = new CompoundTag();
        payload.put(HubSpawnerPreview.NBT_KEY, profile.encode());
        var restore = "setblock " + coordinates + " " + HubSpawnerDecorations.ID + payload;
        var type = HubSpawnerDecorations.blockEntityType();

        commands.performPrefixedCommand(source, restore);
        var first = level.getBlockEntity(pos, type).orElseThrow();
        test.assertValueEqual(first.preview().orElseThrow(), profile, "Native setblock accepts the exact typed owl payload");
        commands.performPrefixedCommand(source, "setblock " + coordinates + " minecraft:air");
        test.assertTrue(level.getBlockState(pos).isAir() && level.getBlockEntity(pos) == null,
                "Clearing the owl removes both the block and its preview data");
        commands.performPrefixedCommand(source, restore);
        var restored = level.getBlockEntity(pos, type).orElseThrow();
        test.assertTrue(first != restored, "The scene reset creates a new Arcana block entity");
        test.assertValueEqual(restored.preview().orElseThrow(), profile, "The reset retains the original owl item, model, and damage");
        test.assertFalse(restored.saveWithFullMetadata(level.registryAccess()).contains("SpawnData"),
                "The recreated owl does not reinstate a mob spawner");
        test.assertEntityNotPresent(EntityTypes.ARMOR_STAND);
        test.succeed();
    }

    private static boolean equalShape(VoxelShape first, VoxelShape second) {
        return !Shapes.joinIsNotEmpty(first, second, BooleanOp.NOT_SAME);
    }
}
