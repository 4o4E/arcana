package dev.mcharry.arcana.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import dev.mcharry.arcana.Arcana;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;

/** Composite in the original UV layout and preserve cutout alpha; armor and held items keep their own layers. */
public final class StoneTextures {
    private static final Identifier COBBLE = Identifier.withDefaultNamespace("textures/block/cobblestone.png");
    private static final int STONE_WEIGHT = 62;
    private static final Map<Identifier, Identifier> COMPOSITES = new HashMap<>();
    private static int[] cobble;
    private static int tileWidth;
    private static int tileHeight;

    private StoneTextures() {}

    static void init() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(Arcana.id("stone_textures"),
                (ResourceManagerReloadListener) resources -> {
                    var textures = Minecraft.getInstance().getTextureManager();
                    COMPOSITES.forEach((original, composite) -> { if (!original.equals(composite)) textures.release(composite); });
                    COMPOSITES.clear();
                    try (var stream = resources.open(COBBLE); var pixels = NativeImage.read(stream)) {
                        tileWidth = pixels.getWidth();
                        tileHeight = pixels.getHeight();
                        cobble = pixels.getPixels();
                    } catch (IOException error) {
                        throw new IllegalStateException("Cannot load the cobblestone texture", error);
                    }
                });
    }

    public static Identifier apply(Identifier original) {
        return COMPOSITES.computeIfAbsent(original, StoneTextures::create);
    }

    private static Identifier create(Identifier original) {
        var game = Minecraft.getInstance();
        var textures = game.getTextureManager();
        var resource = game.getResourceManager().getResource(original);
        var id = Arcana.id("petrified/" + original.getNamespace() + "/" + original.getPath());
        if (resource.isPresent()) {
            try (var stream = resource.get().open(); var base = NativeImage.read(stream)) {
                register(id, base);
                return id;
            } catch (IOException error) {
                LogUtils.getLogger().warn("Cannot compose the petrified texture for {}", original, error);
            }
        } else if (textures.getTexture(original) instanceof DynamicTexture skin && skin.getPixels() != null) {
            register(id, skin.getPixels());
            return id;
        }
        return original;
    }

    private static void register(Identifier id, NativeImage base) {
        var result = new NativeImage(base.getWidth(), base.getHeight(), false);
        for (int y = 0; y < base.getHeight(); y++) {
            for (int x = 0; x < base.getWidth(); x++) {
                int stone = cobble[(y % tileHeight) * tileWidth + x % tileWidth];
                result.setPixel(x, y, blend(base.getPixel(x, y), stone));
            }
        }
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(id::toString, result));
    }

    static int blend(int base, int stone) {
        return (base & 0xFF000000) | channel(base, stone, 16) << 16 | channel(base, stone, 8) << 8 | channel(base, stone, 0);
    }

    private static int channel(int base, int stone, int shift) {
        return ((base >>> shift & 255) * (100 - STONE_WEIGHT) + (stone >>> shift & 255) * STONE_WEIGHT + 50) / 100;
    }
}
