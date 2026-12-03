package dev.mcharry.arcana.client.decor.physical;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import net.fabricmc.fabric.api.client.rendering.v1.BlockColorRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;

public final class HubPhysicalDecorClient {
    private HubPhysicalDecorClient() {}

    public static void init() {
        var stream = HubPhysicalDecorClient.class.getResourceAsStream("/assets/arcana/hub_block/tints.json");
        if (stream == null) throw new IllegalStateException("Missing physical Hub tint catalog");
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            for (var entry : JsonParser.parseReader(reader).getAsJsonObject().entrySet()) {
                var id = Identifier.parse(entry.getKey());
                var source = HubPhysicalDecorations.sources().get(id);
                if (source == null) throw new IllegalStateException("Unknown physical Hub tint target " + id);
                var block = BuiltInRegistries.BLOCK.getValue(id);
                var layers = entry.getValue().getAsJsonArray().asList().stream().map(JsonElement::getAsInt).toList();
                var tints = new ArrayList<BlockTintSource>();
                for (int i = 0; i <= layers.getLast(); ++i) {
                    tints.add(layers.contains(i) ? new FixedTint(source, i) : state -> -1);
                }
                BlockColorRegistry.register(tints, block);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load physical Hub tint catalog", e);
        }
    }

    private record FixedTint(BlockState source, int layer) implements BlockTintSource {
        private BlockTintSource delegate() {
            return Minecraft.getInstance().getBlockColors().getTintSource(source, layer);
        }

        @Override
        public int color(BlockState state) {
            var tint = delegate();
            return tint == null ? -1 : tint.color(source);
        }

        @Override
        public int colorInWorld(BlockState state, BlockAndTintGetter world, BlockPos pos) {
            var tint = delegate();
            return tint == null ? -1 : tint.colorInWorld(source, world, pos);
        }

        @Override
        public int colorAsTerrainParticle(BlockState state, BlockAndTintGetter world, BlockPos pos) {
            var tint = delegate();
            return tint == null ? -1 : tint.colorAsTerrainParticle(source, world, pos);
        }
    }
}
