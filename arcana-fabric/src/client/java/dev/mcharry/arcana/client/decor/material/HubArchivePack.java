package dev.mcharry.arcana.client.decor.material;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

/** Switch the verified archive on for the Hub without committing the choice to global client options. */
public final class HubArchivePack {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Identifier PACK = Identifier.fromNamespaceAndPath("arcana", "hub_archive");
    private static final String PACK_ID = PACK.toString();
    private static final ResourceKey<Level> HUB = ResourceKey.create(Registries.DIMENSION,
        Identifier.withDefaultNamespace("witchcraft_and_wizardry"));

    private boolean inHub;
    private boolean selectedAutomatically;
    private CompletableFuture<Void> reload;

    private HubArchivePack() {}

    public static void register() {
        var owner = FabricLoader.getInstance().getModContainer("arcana").orElseThrow();
        if (!ResourceManagerHelper.registerBuiltinResourcePack(PACK, owner, Component.literal("Arcana Hub Materials"),
                ResourcePackActivationType.NORMAL)) {
            throw new IllegalStateException("The Arcana Hub resource archive is missing");
        }
        ClientTickEvents.END_CLIENT_TICK.register(new HubArchivePack()::tick);
    }

    private void tick(Minecraft client) {
        if (!client.isGameLoadFinished() || client.gui.overlay() != null || reload != null && !reload.isDone()) return;
        boolean currentHub = client.level != null && client.level.dimension().equals(HUB);
        if (currentHub == inHub) return;
        inHub = currentHub;

        var repository = client.getResourcePackRepository();
        var selected = new ArrayList<>(repository.getSelectedIds());
        if (currentHub) {
            if (selected.contains(PACK_ID)) return;
            if (!repository.isAvailable(PACK_ID)) {
                LOGGER.error("The built-in Arcana Hub resource archive is unavailable");
                return;
            }
            selected.add(PACK_ID);
            selectedAutomatically = true;
        } else {
            if (!selectedAutomatically) return;
            selectedAutomatically = false;
            if (!selected.remove(PACK_ID)) return;
        }

        repository.setSelected(selected);
        reload = client.reloadResourcePacks();
        reload.whenComplete((ignored, error) -> {
            if (error != null) {
                LOGGER.error("Arcana Hub resource reload failed", error);
            } else {
                LOGGER.info("Arcana Hub archive active: {}", currentHub);
            }
        });
    }
}
