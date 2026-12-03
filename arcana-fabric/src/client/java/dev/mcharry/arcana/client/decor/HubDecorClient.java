package dev.mcharry.arcana.client.decor;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.mcharry.arcana.decor.HubDecorations;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import net.fabricmc.fabric.api.client.rendering.v1.BlockColorRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;

public final class HubDecorClient {
    private HubDecorClient() {}

    public static void init() {
        EntityRendererRegistry.register(HubDecorations.PLACED_ITEM, ItemRenderer::new);
        EntityRendererRegistry.register(HubDecorations.PLACED_BLOCK, BlockRenderer::new);
        registerBlockTints();
    }

    private static void registerBlockTints() {
        var stream = HubDecorClient.class.getResourceAsStream("/arcana/hub-decoration-tints.json");
        if (stream == null) throw new IllegalStateException("Missing hub decoration tint catalog");
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            for (var entry : JsonParser.parseReader(reader).getAsJsonObject().entrySet()) {
                var proxy = BuiltInRegistries.BLOCK.getValue(Identifier.parse(entry.getKey()));
                var row = entry.getValue().getAsJsonObject();
                var source = BlockState.CODEC.parse(JsonOps.INSTANCE, row.get("source")).getOrThrow();
                var layers = row.getAsJsonArray("layers").asList().stream().map(JsonElement::getAsInt).toList();
                var tints = new ArrayList<BlockTintSource>();
                for (int i = 0; i <= layers.getLast(); ++i) {
                    final int layer = i;
                    tints.add(!layers.contains(i) ? state -> -1 : state -> {
                        var tint = Minecraft.getInstance().getBlockColors().getTintSource(source, layer);
                        return tint == null ? -1 : tint.color(source);
                    });
                }
                BlockColorRegistry.register(tints, proxy);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load hub decoration tint catalog", e);
        }
    }

    // Expose only the protected vanilla constructors. Render state extraction and
    // drawing (including contexts, culling, interpolation, and light) stay vanilla.
    private static final class ItemRenderer extends DisplayRenderer.ItemDisplayRenderer {
        ItemRenderer(EntityRendererProvider.Context context) {
            super(context);
        }
    }

    private static final class BlockRenderer extends DisplayRenderer.BlockDisplayRenderer {
        BlockRenderer(EntityRendererProvider.Context context) {
            super(context);
        }
    }
}
