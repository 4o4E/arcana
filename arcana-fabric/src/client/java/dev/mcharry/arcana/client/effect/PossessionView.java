package dev.mcharry.arcana.client.effect;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.effect.SoulAppearance;
import dev.mcharry.arcana.net.PossessionNet;
import dev.mcharry.arcana.net.PossessionNet.Control;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

public final class PossessionView {
    private static KeyMapping exit;
    private static ClientLevel level;
    private static long session;
    private static int targetId = -1;
    private static boolean ready;
    private static LivingEntity camera;
    private static CameraType oldCamera;
    private static CameraType victimCamera;
    private static float yaw, pitch;
    private static int actions, missingTicks;

    private PossessionView() {}

    public static void init(KeyMapping.Category category) {
        exit = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.arcana_client.possession_exit", InputConstants.KEY_G, category));
        ClientPlayNetworking.registerGlobalReceiver(PossessionNet.View.TYPE, (payload, context) -> receive(context.client(), payload));
    }

    private static void receive(Minecraft client, PossessionNet.View packet) {
        if (packet.target() < 0) {
            if (active() && packet.session() == session) reset(client);
            return;
        }
        if (!active() || session != packet.session()) {
            reset(client);
            session = packet.session();
            level = client.level;
            oldCamera = client.options.getCameraType();
            while (exit.consumeClick()) { /* ignore presses from an earlier session */ }
        }
        targetId = packet.target();
        ready = packet.ready();
    }

    public static boolean active() { return targetId >= 0; }

    public static Component exitHint() {
        return Component.translatable("arcana_client.possession.exit_hint", exit.getTranslatedKeyMessage());
    }

    public static boolean targetLocked(Minecraft client) {
        return client.player != null && SoulAppearance.phase(client.player) != 0;
    }

    public static boolean blocksActions(Minecraft client) { return active() || targetLocked(client); }

    public static void tick(Minecraft client) {
        // Show the victim the same rising skin the caster sees, even in first person.
        if (targetLocked(client) && SoulAppearance.phase(client.player) > 0) {
            if (victimCamera == null) {
                victimCamera = client.options.getCameraType();
                KeyMapping.releaseAll();
            }
            client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        } else if (victimCamera != null) {
            client.options.setCameraType(victimCamera);
            victimCamera = null;
        }
        if (!active()) return;
        if (client.player == null || client.level == null || client.level != level || !client.player.isAlive()) {
            reset(client);
            return;
        }
        boolean release = exit.consumeClick();
        if (release) {
            send(Control.EXIT);
            return;
        }
        if (!ready) return;
        if (!(level.getEntity(targetId) instanceof LivingEntity target) || !target.isAlive()) {
            if (client.getCameraEntity() == camera && camera != null) client.setCameraEntity(client.player);
            camera = null;
            actions = 0;
            // Allow tracking packets to catch up, but do not keep draining mana for an unavailable view.
            if (++missingTicks >= 20) send(Control.EXIT);
            return;
        }
        missingTicks = 0;
        if (camera != target || client.getCameraEntity() != target) {
            camera = target;
            yaw = target.getYRot();
            pitch = target.getXRot();
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.setCameraEntity(target);
        }
        int buttons = 0;
        if (client.gui.screen() == null && client.gui.overlay() == null && client.isWindowActive()) {
            var options = client.options;
            if (options.keyUp.isDown()) buttons |= Control.FORWARD;
            if (options.keyDown.isDown()) buttons |= Control.BACK;
            if (options.keyLeft.isDown()) buttons |= Control.LEFT;
            if (options.keyRight.isDown()) buttons |= Control.RIGHT;
            if (options.keyJump.isDown()) buttons |= Control.JUMP;
            if (options.keyShift.isDown()) buttons |= Control.SNEAK;
            if (options.keySprint.isDown()) buttons |= Control.SPRINT;
            buttons |= actions;
            if (options.keyUse.isDown()) buttons |= Control.HOLD_USE;
        }
        actions = 0;
        send(buttons);
    }

    public static void click(int action) { if (ready && camera != null) actions |= action; }

    public static boolean aimingAt(net.minecraft.world.entity.Entity entity) {
        return camera != null && entity == camera;
    }
    public static float yaw() { return yaw; }
    public static float pitch() { return pitch; }

    private static void send(int buttons) {
        if (ClientPlayNetworking.canSend(Control.TYPE)) ClientPlayNetworking.send(new Control(session, buttons, yaw, pitch));
    }

    public static boolean turn(double dx, double dy) {
        if (!active()) return false;
        if (camera != null) {
            yaw = Mth.wrapDegrees(yaw + (float) dx * .15f);
            pitch = Mth.clamp(pitch + (float) dy * .15f, -90, 90);
        }
        return true;
    }

    public static void reset(Minecraft client) {
        if (camera != null && client.getCameraEntity() == camera) client.setCameraEntity(client.player);
        if (oldCamera != null) client.options.setCameraType(oldCamera);
        if (victimCamera != null) client.options.setCameraType(victimCamera);
        victimCamera = null;
        level = null;
        targetId = -1;
        ready = false;
        actions = 0;
        missingTicks = 0;
        yaw = pitch = 0;
        oldCamera = null;
        camera = null;
    }
}
