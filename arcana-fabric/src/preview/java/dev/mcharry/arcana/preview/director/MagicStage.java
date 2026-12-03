package dev.mcharry.arcana.preview.director;

import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.item.ArcanaItems;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** The entire set is ordinary blocks and entities, built on the private integrated server thread. */
record MagicStage(BlockPos origin) {
    static final String DUEL_SPELL = "expelliarmus";
    private static final int FLOOR_Y = 63;
    private static final Block COPPER_TRIM = Blocks.CUT_COPPER.waxed().unaffected();
    private static final Block TEAL_TRIM = Blocks.CUT_COPPER.waxed().weathered();

    static MagicStage prepare(ServerPlayer player, Path openedSave) throws IOException {
        var server = player.level().getServer();
        var level = player.level();
        if (!server.isSameThread() || server.isPublished() || server.getPlayerList().getPlayerCount() != 1
                || !server.getWorldPath(LevelResource.ROOT).toRealPath().equals(openedSave)
                || level != server.overworld() || !(level.getChunkSource().getGenerator() instanceof FlatLevelSource)) {
            throw new IllegalStateException("Staging is restricted to the isolated, flat, unpublished quick-play save");
        }

        var rules = level.getGameRules();
        rules.set(GameRules.ADVANCE_TIME, false, server);
        rules.set(GameRules.ADVANCE_WEATHER, false, server);
        rules.set(GameRules.SPAWN_MOBS, false, server);
        var weather = level.getWeatherData();
        weather.setRaining(false);
        weather.setThundering(false);
        level.setRainLevel(0);
        level.setThunderLevel(0);
        server.clockManager().setTotalTicks(level.registryAccess().getOrThrow(WorldClocks.OVERWORLD), 12650L);

        // Center wholly within the already-loaded spawn neighborhood, with enough clearance above flat terrain.
        BlockPos spawn = level.getRespawnData().pos();
        var stage = new MagicStage(new BlockPos(spawn.getX(), FLOOR_Y, spawn.getZ()));
        stage.build(level);
        player.setGameMode(GameType.CREATIVE);
        player.getAbilities().flying = false;
        player.onUpdateAbilities();
        var wand = ArcanaItems.wand();
        ArcanaItems.setWandOwner(wand, player.getUUID());
        player.getInventory().setSelectedSlot(0);
        player.getInventory().setItem(0, wand);
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastFullState();
        for (var spell : SpellCatalog.all()) {
            if (!Combat.known(player).contains(spell.id())) Combat.learn(player, spell.id());
        }
        Combat.sync(player);
        Vec3 start = stage.playerMark();
        player.teleportTo(level, start.x, start.y, start.z, Set.of(), 180.0f, 0.0f, true);
        return stage;
    }

    IronGolem addHitTarget(ServerPlayer player) {
        var level = player.level();
        var target = EntityTypes.IRON_GOLEM.create(level, EntitySpawnReason.COMMAND);
        if (target == null) throw new IllegalStateException("Could not create the basic hit target");
        target.setNoAi(true);
        target.setSilent(true);
        target.setPersistenceRequired();
        target.snapTo(point(.5, 1, -3.5), 0, 0);
        if (!level.noBlockCollision(target, target.getBoundingBox()) || !level.addFreshEntity(target)) {
            throw new IllegalStateException("The basic hit target could not enter the stage");
        }
        return target;
    }

    static ItemStack openBook(ServerPlayer player) {
        var server = player.level().getServer();
        // Grant two pages via the real admin command, only in the verified single-player preview copy.
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "arcana pages @a[limit=1] 2");
        var wand = player.getMainHandItem().copy();
        if (!ArcanaItems.isWand(wand)) throw new IllegalStateException("No owner wand to restore after the book scene");
        var book = new ItemStack(SpellBook.item());
        setHeldItem(player, book);
        if (!book.use(player.level(), player, InteractionHand.MAIN_HAND).consumesAction()) {
            throw new IllegalStateException("The actual main-hand spellbook use did not consume the interaction");
        }
        return wand;
    }

    static void setHeldItem(ServerPlayer player, ItemStack stack) {
        var inventory = player.getInventory();
        inventory.setItem(inventory.getSelectedSlot(), stack);
        inventory.setChanged();
        player.inventoryMenu.broadcastFullState();
    }

    TrainingDummy addOpponent(ServerPlayer player) {
        var level = player.level();
        var dummy = TrainingDummy.TYPE.create(level, EntitySpawnReason.COMMAND);
        if (dummy == null) throw new IllegalStateException("Could not create the real Arcana training dummy");
        Vec3 mark = point(0.5, 1.0, -9.5);
        dummy.snapTo(mark, 0, 0);
        dummy.setYHeadRot(0);
        dummy.setYBodyRot(0);
        dummy.setItemSlot(EquipmentSlot.MAINHAND, ArcanaItems.wand());
        dummy.setCustomName(Component.literal("Duel Practice"));
        if (!level.noBlockCollision(dummy, dummy.getBoundingBox()) || !level.addFreshEntity(dummy)) {
            throw new IllegalStateException("The training dummy could not enter the stage");
        }
        return dummy;
    }

    void startClash(ServerPlayer player, TrainingDummy dummy) {
        requireOpponent(player, dummy);
        // Simultaneous real chants; Combat itself releases both bolts, tests collision, and owns the QTE.
        Combat.cast(player, DUEL_SPELL);
        Combat.castNpc(dummy, "avada_kedavra", 1);
    }

    void startCancel(ServerPlayer player, TrainingDummy dummy) {
        requireOpponent(player, dummy);
        // A fresh, anchored opponent has no NPC cooldown. Both real bolts start in this same task.
        Combat.basic(player);
        Combat.castNpc(dummy, "basic", 1);
    }

    private static void requireOpponent(ServerPlayer player, TrainingDummy dummy) {
        if (dummy == null || !dummy.isAlive() || dummy.level() != player.level()) {
            throw new IllegalStateException("Training dummy was not ready for the duel");
        }
    }

    Vec3 cancelMark() { return point(.5, 2.60, -3); }
    BlockPos backRune() { return origin.offset(0, 2, -14); }
    Vec3 playerMark() { return point(0.5, 1.0, 3.5); }
    Vec3 point(double x, double y, double z) { return new Vec3(origin.getX() + x, origin.getY() + y, origin.getZ() + z); }

    private void build(ServerLevel level) {
        for (int x = -9; x <= 9; x++) {
            for (int z = -15; z <= 10; z++) {
                if (Math.abs(x) == 9 && (z <= -14 || z >= 9)) continue;
                Block floor = (Math.abs(x) == 8 || z == 9 || z == -14) ? Blocks.COPPER_BLOCK.waxed().weathered()
                        : Math.abs(x) == 1 ? Blocks.POLISHED_BLACKSTONE : Blocks.DEEPSLATE_TILES;
                int ring = (int) Math.round(Math.hypot(x, (z + 4) * .83));
                if (ring == 5) floor = x % 3 == 0 || z % 3 == 0 ? COPPER_TRIM : Blocks.POLISHED_DEEPSLATE;
                if (x == 0 && (z == -10 || z == -4 || z == 3)) floor = Blocks.OCHRE_FROGLIGHT;
                if ((Math.abs(x) == 5 || Math.abs(x) == 7) && (z == -9 || z == -3 || z == 4)) floor = Blocks.PEARLESCENT_FROGLIGHT;
                put(level, x, 0, z, floor);
            }
        }
        for (int x = -8; x <= 8; x++) {
            int crown = 4 + (8 - Math.abs(x)) / 2;
            for (int y = 1; y <= crown; y++) {
                Block wall = y == crown ? TEAL_TRIM : y == 1 ? Blocks.CHISELED_POLISHED_BLACKSTONE : Blocks.POLISHED_BLACKSTONE_BRICKS;
                if (y > 1 && Math.abs(x) <= 2 && Math.abs(x) + Math.abs(y - 4) <= 3) {
                    wall = Math.abs(x) + Math.abs(y - 4) == 3 ? COPPER_TRIM : Blocks.AMETHYST_BLOCK;
                    if (x == 0 && y == 4) wall = Blocks.PEARLESCENT_FROGLIGHT;
                }
                put(level, x, y, -14, wall);
            }
        }
        for (int side : new int[]{-1, 1}) {
            column(level, side * 6, -13, 7);
            column(level, side * 8, -8, 5);
            column(level, side * 8, -2, 4);
            column(level, side * 8, 6, 3);
            for (int z = -12; z <= 7; z++) put(level, side * 9, 1, z, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
            for (int z : new int[]{-10, -4, 2}) {
                put(level, side * 4, 1, z, Blocks.CHISELED_POLISHED_BLACKSTONE);
                put(level, side * 4, 2, z, Blocks.PEARLESCENT_FROGLIGHT);
                put(level, side * 4, 3, z, Blocks.STAINED_GLASS.purple());
                put(level, side * 3, 1, z + 1, Blocks.DYED_CANDLE.purple().defaultBlockState()
                        .setValue(CandleBlock.CANDLES, 3).setValue(CandleBlock.LIT, true));
            }
        }
    }

    private void column(ServerLevel level, int x, int z, int height) {
        put(level, x, 1, z, Blocks.CUT_COPPER.waxed().oxidized());
        for (int y = 2; y < height; y++) put(level, x, y, z, y == 3 ? Blocks.OCHRE_FROGLIGHT : Blocks.POLISHED_BASALT);
        put(level, x, height, z, COPPER_TRIM);
        put(level, x, height + 1, z, Blocks.SOUL_LANTERN);
    }

    private void put(ServerLevel level, int x, int y, int z, Block block) {
        put(level, x, y, z, block.defaultBlockState());
    }

    private void put(ServerLevel level, int x, int y, int z, BlockState state) {
        level.setBlock(origin.offset(x, y, z), state, Block.UPDATE_ALL);
    }
}
