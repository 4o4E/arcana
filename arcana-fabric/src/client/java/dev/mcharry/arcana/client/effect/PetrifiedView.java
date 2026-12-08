package dev.mcharry.arcana.client.effect;

import dev.mcharry.arcana.effect.Petrification;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

public final class PetrifiedView {
    private static LocalPlayer subject;
    private static CameraType previous;

    private PetrifiedView() {}

    public static boolean locked(Minecraft client) {
        return client.player != null && client.player.isAlive() && Petrification.progress(client.player) > 0;
    }

    public static void tick(Minecraft client) {
        if (subject != client.player || !locked(client)) reset(client);
        if (!locked(client)) return;
        if (subject == null) {
            subject = client.player;
            previous = client.options.getCameraType();
            KeyMapping.releaseAll();
            if (client.gui.screen() != null) {
                subject.closeContainer();
                client.gui.setScreen(null);
            }
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
    }

    public static void reset(Minecraft client) {
        if (subject == null) return;
        client.options.setCameraType(previous);
        subject = null;
        previous = null;
        KeyMapping.releaseAll();
    }
}
