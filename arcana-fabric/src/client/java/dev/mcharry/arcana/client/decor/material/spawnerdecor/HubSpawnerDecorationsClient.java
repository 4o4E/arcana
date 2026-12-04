package dev.mcharry.arcana.client.decor.material.spawnerdecor;

import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerDecorations;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;

public final class HubSpawnerDecorationsClient {
    private HubSpawnerDecorationsClient() {}

    public static void init() {
        BlockEntityRenderers.register(HubSpawnerDecorations.blockEntityType(), HubSpawnerDecorationRenderer::new);
    }
}
