package dev.mcharry.arcana.decor.restored;

import com.mojang.serialization.Codec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

public final class RestoredPaletteGameTests {
    @GameTest
    public void restoredSavedPalettes(GameTestHelper test) throws Exception {
        var codec = PalettedContainerFactory.create(test.getLevel().registryAccess()).blockStatesContainerCodec();
        for (var entry : HubRestoredBlocks.sources().entrySet()) {
            var restored = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            var original = entry.getValue();
            var originalId = BuiltInRegistries.BLOCK.getKey(original).toString();
            var restoredId = entry.getKey().toString();
            verifyDefaults(codec, originalId, original.defaultBlockState());
            verifyDefaults(codec, restoredId, restored.defaultBlockState());
            for (BlockState oldState : original.getStateDefinition().getPossibleStates()) {
                String old = BlockStateParser.serialize(oldState);
                var desired = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK,
                        restoredId + old.substring(originalId.length()), false).blockState();
                verifyCompound(codec, originalId, oldState);
                verifyCompound(codec, restoredId, desired);
            }
            System.out.println("ARCANA_RESTORED_PALETTE_PROOF " + originalId + " " + restoredId);
        }
        test.succeed();
    }

    private static void verifyCompound(Codec<PalettedContainer<BlockState>> codec, String id, BlockState expected) {
        var state = new CompoundTag();
        state.putString("id", id);
        var values = new CompoundTag();
        expected.getValues().forEach(value -> values.putString(value.property().getName(), value.valueName()));
        if (!values.isEmpty()) state.put("properties", values);
        var palette = new ListTag();
        palette.add(state);
        var data = new CompoundTag();
        data.put("palette", palette);
        verify(codec, id + " compound", data, expected, false);
    }

    private static void verifyDefaults(Codec<PalettedContainer<BlockState>> codec, String id, BlockState expected) throws IOException {
        verify(codec, id + " compact", defaultPalette(id, false), expected, false);
        verify(codec, id + " wrapped", defaultPalette(id, true), expected, true);
    }

    private static void verify(Codec<PalettedContainer<BlockState>> codec, String label, CompoundTag tag,
                               BlockState state, boolean mixed) {
        var cells = codec.parse(NbtOps.INSTANCE, tag).getOrThrow();
        if (cells.get(0, 0, 0) != state || mixed && cells.get(1, 0, 0) != Blocks.STONE.defaultBlockState()) {
            throw new IllegalStateException("The native chunk palette decoded the wrong state for " + label);
        }
    }

    private static CompoundTag defaultPalette(String id, boolean wrapped) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeByte(10);
            output.writeUTF("");
            output.writeByte(9);
            output.writeUTF("palette");
            output.writeByte(wrapped ? 10 : 8);
            output.writeInt(wrapped ? 2 : 1);
            if (wrapped) {
                // 26.3 writes mixed palettes as compounds with an empty key around scalars.
                writeString(output, "", id);
                output.writeByte(0);
                writeString(output, "id", "minecraft:stone");
                output.writeByte(0);
                output.writeByte(12);
                output.writeUTF("data");
                output.writeInt(256);
                for (int index = 0; index < 256; index++) output.writeLong(index == 0 ? 16 : 0);
            } else {
                output.writeUTF(id);
            }
            output.writeByte(0);
        }
        return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private static void writeString(DataOutputStream output, String key, String value) throws IOException {
        output.writeByte(8);
        output.writeUTF(key);
        output.writeUTF(value);
    }
}
