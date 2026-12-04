package dev.mcharry.arcana.client.decor.material.spawnerdecor;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerDecorationBlockEntity;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerPreview;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.SpawnerRenderer;
import net.minecraft.client.renderer.blockentity.TrialSpawnerRenderer;
import net.minecraft.client.renderer.blockentity.state.SpawnerRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

final class HubSpawnerDecorationRenderer implements BlockEntityRenderer<HubSpawnerDecorationBlockEntity, SpawnerRenderState> {
    private final EntityRenderDispatcher dispatcher;
    // At most one cache slot per allowlisted profile. Detached previews must not retain old client worlds.
    private final Map<HubSpawnerPreview, WeakReference<Entity>> models = new HashMap<>();

    HubSpawnerDecorationRenderer(BlockEntityRendererProvider.Context context) {
        dispatcher = context.entityRenderer();
    }

    @Override
    public SpawnerRenderState createRenderState() {
        return new SpawnerRenderState();
    }

    @Override
    public void extractRenderState(HubSpawnerDecorationBlockEntity blockEntity, SpawnerRenderState state,
            float partialTick, Vec3 camera, ModelFeatureRenderer.CrumblingOverlay overlay) {
        BlockEntityRenderer.super.extractRenderState(blockEntity, state, partialTick, camera, overlay);
        state.displayEntity = null;
        Level level = blockEntity.getLevel();
        HubSpawnerPreview preview = blockEntity.preview().orElse(null);
        if (level == null || !level.isClientSide() || preview == null) return;
        // RequiredPlayerRange was zero: the old BaseSpawner never advanced its client spin.
        TrialSpawnerRenderer.extractSpawnerData(state, partialTick, detached(preview, level), dispatcher, 0, 0);
    }

    @Override
    public void submit(SpawnerRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        if (state.displayEntity != null) {
            SpawnerRenderer.submitEntityInSpawner(pose, collector, state.displayEntity, dispatcher, state.spin, state.scale, camera);
        }
    }

    private Entity detached(HubSpawnerPreview preview, Level level) {
        var cached = models.get(preview);
        Entity entity = cached == null ? null : cached.get();
        if (entity == null || entity.level() != level) {
            // Mirror BaseSpawner#getOrCreateDisplayEntity, including ID -1 (held item render seed).
            // The sanitized fixed template has no position or passengers, and this loader does not
            // register the transient client object in the level or allow it to tick.
            entity = EntityType.loadEntityRecursive(armorStandTag(preview), level,
                    new EntitySpawnRequest(EntitySpawnReason.SPAWNER, true), model -> {
                        model.setId(-1);
                        return model;
                    });
            if (entity != null) models.put(preview, new WeakReference<>(entity));
        }
        return entity;
    }

    static CompoundTag armorStandTag(HubSpawnerPreview preview) {
        var components = new CompoundTag();
        components.putString("minecraft:item_model", preview.model().toString());
        components.putInt("minecraft:damage", preview.damage());
        components.put("minecraft:unbreakable", new CompoundTag());

        var mainHand = new CompoundTag();
        mainHand.putString("id", preview.item().toString());
        mainHand.putInt("count", 1);
        mainHand.put("components", components);
        var equipment = new CompoundTag();
        equipment.put("mainhand", mainHand);

        var arms = new ListTag();
        arms.add(FloatTag.valueOf(30));
        arms.add(FloatTag.valueOf(0));
        arms.add(FloatTag.valueOf(0));
        var pose = new CompoundTag();
        pose.put("RightArm", arms);
        pose.put("LeftArm", arms.copy());

        var stand = new CompoundTag();
        stand.putString("id", "minecraft:armor_stand");
        stand.putBoolean("Invisible", true);
        stand.put("Pose", pose);
        stand.put("equipment", equipment);
        return stand;
    }
}
