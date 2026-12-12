package dev.mcharry.arcana.nature;

import com.mojang.serialization.Codec;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.permit.FieldPermits;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** A journal can change hands. Course credit belongs to the participant, not the item. */
public final class FieldLessons {
    private static final AttachmentType<List<String>> COMPLETED = AttachmentRegistry.create(
            Arcana.id("field_lessons"), b -> b.persistent(Codec.STRING.listOf()).copyOnDeath());

    private FieldLessons() {}

    public static void init() {} // Register the attachment during common initialization.

    static List<String> learned(ServerPlayer player) {
        return ((AttachmentTarget) player).getAttachedOrElse(COMPLETED, List.of());
    }

    public static boolean has(ServerPlayer player, String species) {
        return learned(player).contains(species);
    }

    public static boolean complete(ServerPlayer player, String species) {
        if (player == null || !player.isAlive() || player.isSpectator() || SpellEffects.restrained(player)
                || !FieldPermits.species().contains(species) || has(player, species)) return false;
        var entries = new ArrayList<>(learned(player));
        entries.add(species);
        ((AttachmentTarget) player).setAttached(COMPLETED, List.copyOf(entries));
        if (player.connection != null) {
            player.sendSystemMessage(Component.translatable("arcana.field.completed",
                    Component.translatable("entity.arcana." + species), entries.size(), FieldPermits.species().size()));
        }
        return true;
    }
}
