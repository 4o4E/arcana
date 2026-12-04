package dev.mcharry.arcana.preview.director;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.book.BookNet;
import dev.mcharry.arcana.book.BookProfile;
import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.book.SpellBookScreen;
import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.preview.capture.PreviewCapture;
import dev.mcharry.arcana.preview.director.mixin.PreviewArcanaStateMixin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.DatapackLoadFailureScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.main.GameConfig;
import net.minecraft.client.quickplay.QuickPlay;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class PreviewDirector implements ClientModInitializer {
    private static final String WHEEL = "dev.mcharry.arcana.client.SpellWheelScreen";
    private static final int[] ARROWS = {InputConstants.KEY_UP, InputConstants.KEY_RIGHT,
            InputConstants.KEY_DOWN, InputConstants.KEY_LEFT};
    private static final int SLOTS = BookProfile.SLOTS_PER_PAGE;
    private static final int MAX_BASIC_TRIALS = 16;
    private static final int BINDING_KEY = InputConstants.KEY_K;
    private static final long CLASH_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final long CLASH_FIRST_TAP = TimeUnit.MILLISECONDS.toNanos(320);
    private static final long CLASH_LAST_TAP = TimeUnit.MILLISECONDS.toNanos(2200);
    private static final long CLASH_TAP_INTERVAL = TimeUnit.MILLISECONDS.toNanos(90);
    private static volatile PreviewDirector instance;

    private enum Phase { BOOT, SMOKE, WORLD, STAGE, FIRST_PERSON, BASIC, CLASH, BOOK_OPEN, BOOK, WHEEL_READY, WHEEL, CANCEL, RIDING, SPELLS, FLUSH, STOPPED }
    private enum BookStep { PAGE, PAGE_ACK, SHORT, SHORT_CHECK, INVALID, VALID, DRAG_MOVE, DRAG_RELEASE,
        INVALID_CHECK, EQUIP_ACK, KEYCAP, KEY_PRESS, KEY_RELEASE, BOUND, CLOSE }
    private record HitTarget(IronGolem entity, float initialHealth) { }
    private record CancelObservation(Vec3 point, Vec3 direction, long tick, int count) { }
    private record EquipObservation(int page, int slot, String spell, int count) { }
    private record FinisherStart(ServerLevel level, int entity, int variant, long tick, int count) { }
    private record FinisherLaunch(FinisherStart start, long tick, Vec3 origin, Vec3 direction, int count) { }
    private record CapturedFinisher(int variant, String section, long delay) { }
    private record Point(double x, double y) { }
    private record ClashWindow(int round, int next, boolean finished, long nanos) { }

    private static final class ClashRender {
        int frames;
        float first, last = 1, pulse;
        boolean invalid, quietAtStart, quietAfterPulse;

        void sample(int key, int expected, float remaining, float flash, boolean tapped) {
            if (key != expected || !Float.isFinite(remaining) || remaining < 0 || remaining > 1
                    || remaining > last + .00001f || !Float.isFinite(flash) || flash < 0 || flash > 1
                    || !tapped && flash > 0) invalid = true;
            if (frames++ == 0) first = remaining;
            last = remaining;
            quietAtStart |= !tapped && flash == 0;
            pulse = Math.max(pulse, flash);
            quietAfterPulse |= tapped && pulse >= .2f && flash == 0;
        }

        boolean valid() {
            return !invalid && frames >= 8 && first >= .75f && last <= .23f
                    && first - last >= .6f && quietAtStart && pulse >= .2f && quietAfterPulse;
        }

        @Override public String toString() {
            return "frames=" + frames + " remaining=" + first + "->" + last + " pulse=" + pulse
                    + " quietAtStart=" + quietAtStart + " quietAfterPulse=" + quietAfterPulse + " invalid=" + invalid;
        }
    }

    private final boolean smoke = Boolean.getBoolean("arcana.preview.smoke");
    private final boolean ridingMode = Boolean.getBoolean("arcana.preview.riding");
    private RidingPreview riding;
    private final boolean recordSpells = Boolean.getBoolean("arcana.preview.spells");
    private SpellTakes spellTakes;
    private volatile Phase phase = Phase.BOOT;
    private long phaseStart = System.nanoTime();
    private int age;
    private String failure;
    private Path save;
    private boolean safeMode;
    private Screen backupPrompt;
    private IntegratedServer server;
    private UUID owner;
    private CompletableFuture<MagicStage> preparing;
    private MagicStage stage;
    private int settled;
    private CompletableFuture<HitTarget> preparingTarget;
    private HitTarget hitTarget;
    private float targetHealth;
    private CompletableFuture<Float> healthCheck;
    private int castsSent, combosSeen, hitsSeen, lastCast, lastMotion;
    private int basicTrial, castingFrom, finisherVariant = -1;
    private String basicSection;
    private final List<CapturedFinisher> capturedFinishers = new ArrayList<>(2);
    private volatile FinisherStart finisherStart;
    private volatile FinisherLaunch finisherLaunch;
    private int serverFinisherVariant = -1; // Integrated server thread only.

    private CompletableFuture<TrainingDummy> opponent;
    private CompletableFuture<Void> duel;
    private boolean clashStarted, winningMotion;
    private long clashMatch;
    private int round = -1;
    private int direction, tapsThisRound, totalTaps;
    private long promptedAtNanos, nextTapNanos;
    private int heldArrow = -1;
    private int clashEnded = -1;
    private ClashRender clashRender;
    private final ConcurrentLinkedQueue<ClashWindow> clashWindows = new ConcurrentLinkedQueue<>();
    private Object serverClashRounds; // Integrated server thread only.

    private CompletableFuture<ItemStack> bookOpen;
    private CompletableFuture<Void> wandRestore;
    private Screen chapterScreen;
    private BookNet.Snapshot stableBook, beforePage;
    private List<String> bookSpells, wheelSlots;
    private int bookPage, bookSlot, nextBookAction, dragStartedAt;
    private long mousePressedAt;
    private BookStep bookStep;
    private String proofSpell, dragSpell;
    private Point dragFrom, dragTo;
    private boolean validDrop;
    private volatile EquipObservation equipObservation;
    private final Map<String, Identifier> bookIcons = new HashMap<>(), wheelIcons = new HashMap<>();
    private boolean wheelIconsVerified;

    private CompletableFuture<Void> cancelCast;
    private int cancelDummyId = -1, cancelSeenAt = -1;
    private boolean cancelPlayerMotion, cancelDummyMotion;
    private volatile ServerLevel cancelLevel;
    private volatile CancelObservation cancellation;

    @Override
    public void onInitializeClient() {
        instance = this;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        if (ridingMode) ServerTickEvents.END_SERVER_TICK.register(RidingPreview::observeServerTick);
    }

    private void tick(Minecraft client) {
        age++;
        try {
            switch (phase) {
                case BOOT -> boot(client);
                case SMOKE -> {
                    require(client.gui.screen() instanceof TitleScreen && client.gui.overlay() == null,
                            "Smoke title screen interrupted");
                    if (age >= 42) finish(null);
                }
                case WORLD -> awaitWorld(client);
                case STAGE -> awaitStage(client);
                case FIRST_PERSON, BASIC -> basics(client);
                case CLASH -> clash(client);
                case BOOK_OPEN -> awaitBook(client);
                case BOOK -> book(client);
                case WHEEL_READY -> openWheel(client);
                case WHEEL -> wheel(client);
                case CANCEL -> cancel(client);
                case RIDING -> {
                    timeout(85, "Isolated chair/broom check did not finish");
                    if (riding.tick(client)) finish(null);
                }
                case SPELLS -> {
                    if (spellTakes.tick(client)) finish(spellTakes.failure());
                }
                case FLUSH -> flush(client);
                case STOPPED -> { }
            }
        } catch (RuntimeException | IOException e) {
            if (phase == Phase.FLUSH) {
                stop(client, "Capture flush failed: " + e);
            } else if (phase != Phase.STOPPED) {
                e.printStackTrace(System.err);
                finish(phase + ": " + e);
            }
        }
    }

    private void boot(Minecraft client) throws IOException {
        if (!client.isGameLoadFinished() || !(client.gui.screen() instanceof TitleScreen) || client.gui.overlay() != null) {
            timeout(90, "Minecraft never reached its initialized title screen");
            return;
        }
        require(client.player == null && client.getConnection() == null && !client.hasSingleplayerServer(),
                "Preview must start from a fresh, disconnected client");
        if (smoke) {
            System.out.println("ARCANA_PREVIEW_SMOKE phase=rendered_title_screen game_world=false");
            begin(Phase.SMOKE, "smoke");
            return;
        }
        String worldId = System.getProperty("arcana.preview.world", "arcana-preview");
        require(worldId.matches("arcana-preview(?:-[a-zA-Z0-9_-]+)?"), "Not a reserved preview save ID: " + worldId);
        Path saves = client.gameDirectory.toPath().toRealPath().resolve("saves");
        Path world = client.getLevelSource().getLevelPath(worldId);
        if (recordSpells && !Files.exists(world)) {
            save = world.toAbsolutePath().normalize();
            require(save.equals(saves.resolve(worldId)), "The fresh spell fixture must stay in this client's saves");
            client.options.renderDistance().set(4);
            client.options.simulationDistance().set(5);
            begin(Phase.WORLD, null);
            client.createWorldOpenFlows().createFreshLevel(worldId,
                    new net.minecraft.world.level.LevelSettings("Arcana Spell Takes", GameType.CREATIVE,
                            net.minecraft.world.level.LevelSettings.DifficultySettings.DEFAULT, true,
                            net.minecraft.world.level.WorldDataConfiguration.DEFAULT),
                    new net.minecraft.world.level.levelgen.WorldOptions(3123, false, false),
                    lookup -> lookup.lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.FLAT).value().createWorldDimensions(),
                    client.gui.screen());
            return;
        }
        save = world.toRealPath();
        require(save.equals(saves.resolve(worldId)) && Files.isRegularFile(save.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS),
                "The copied local preview save is missing or resolves outside this client's saves: " + save);

        client.options.pauseOnLostFocus = false;
        client.options.renderDistance().set(3);
        client.options.simulationDistance().set(5);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        begin(Phase.WORLD, null);
        System.out.println("ARCANA_PREVIEW_WORLD quickplay_singleplayer=" + worldId);
        // Realms is not used by the singleplayer QuickPlay variant. Never look up or join a network address.
        QuickPlay.connect(client, new GameConfig.QuickPlaySinglePlayerData(worldId), null);
    }

    private void awaitWorld(Minecraft client) {
        Screen screen = client.gui.screen();
        if (screen instanceof DatapackLoadFailureScreen) {
            require(!safeMode, "Native Safe Mode did not load the copied flat save");
            safeMode = true;
            System.out.println("ARCANA_PREVIEW_WORLD fallback=native_safe_mode copy_only=true");
            press(client, screen, "datapackFailure.safeMode");
            return;
        }
        if (screen instanceof BackupConfirmScreen && backupPrompt != screen) {
            backupPrompt = screen;
            System.out.println("ARCANA_PREVIEW_WORLD warning=backup_prompt copy_only=true");
            press(client, screen, "selectWorld.backupJoinSkipButton");
            return;
        }
        if (screen instanceof DisconnectedScreen || screen instanceof AlertScreen || age > 20 && screen instanceof TitleScreen) {
            throw new IllegalStateException("Native Quick Play could not open the copied save: " + screen.getTitle().getString());
        }
        server = client.getSingleplayerServer();
        if (server == null || !client.hasSingleplayerServer() || client.player == null || client.level == null
                || client.gameMode == null || client.gui.overlay() != null || screen != null
                || !ClientPlayNetworking.canSend(ArcanaNet.Basic.TYPE)) {
            timeout(100, "Integrated level, game mode, or Arcana packet channel did not become ready; screen=" + screen);
            return;
        }
        owner = client.player.getUUID();
        if (ridingMode) {
            riding = new RidingPreview(server, owner, save);
            begin(Phase.RIDING, null);
        } else {
            preparing = onServer(() -> MagicStage.prepare(serverPlayer(), save));
            begin(Phase.STAGE, null);
        }
    }

    private void awaitStage(Minecraft client) {
        timeout(75, "The private stage, wand, and damageable target did not synchronize");
        if (stage == null && preparing.isDone()) stage = preparing.join();
        if (stage == null || client.player == null || client.level == null || client.gameMode == null
                || client.gameMode.getPlayerMode() != GameType.CREATIVE || client.gui.screen() != null
                || client.gui.overlay() != null || !ArcanaClient.holdingWand(client)
                || client.player.position().distanceToSqr(stage.playerMark()) > .5
                || !client.level.getBlockState(stage.backRune()).is(Blocks.AMETHYST_BLOCK)
                || !client.levelRenderer.isSectionCompiledAndVisible(stage.backRune(), 0)
                || !client.levelRenderer.isSectionCompiledAndVisible(stage.origin().offset(0, 0, 3), 0)) {
            settled = 0;
            return;
        }
        if (++settled < 12) return;
        require(client.isWindowActive(), "Hidden capture must simulate Minecraft's active flag for real inputs");
        if (recordSpells) {
            spellTakes = new SpellTakes(server, owner, stage);
            begin(Phase.SPELLS, null);
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        preparingTarget = prepareTarget(null);
        begin(Phase.FIRST_PERSON, null);
    }

    private CompletableFuture<HitTarget> prepareTarget(HitTarget old) {
        return onServer(() -> {
            if (old != null) old.entity().discard();
            var target = stage.addHitTarget(serverPlayer());
            return new HitTarget(target, target.getHealth());
        });
    }

    private boolean basicPhase() { return phase == Phase.FIRST_PERSON || phase == Phase.BASIC; }

    private void basics(Minecraft client) throws IOException {
        boolean firstPerson = phase == Phase.FIRST_PERSON;
        require(ArcanaClient.worldInput(client), "Real world input became unavailable during basic combat");
        require(client.options.getCameraType().isFirstPerson() == firstPerson, "Capture camera changed unexpectedly");
        timeout(firstPerson ? 40 : 240, firstPerson ? "Real first-person four-hit combo did not complete"
                : "Both real third-person four-hit finisher variants did not complete");
        if (basicSection == null) {
            if (!preparingTarget.isDone()) return;
            hitTarget = preparingTarget.join();
            if (!(client.level.getEntity(hitTarget.entity().getId()) instanceof IronGolem)) return;
            targetHealth = hitTarget.initialHealth();
            basicSection = firstPerson ? "first-person" : String.format(Locale.ROOT, "basic-%02d", ++basicTrial);
            castingFrom = age + (firstPerson ? 36 : 18);
            PreviewCapture.section(basicSection);
            System.out.println("ARCANA_PREVIEW_SECTION " + basicSection);
            if (firstPerson) {
                var model = client.player.getMainHandItem().get(DataComponents.ITEM_MODEL);
                require(model != null, "Owner wand lacks its real item model");
                System.out.println("ARCANA_PREVIEW_FP_IDLE model=" + model + " hand="
                        + client.player.getMainArm().name().toLowerCase(Locale.ROOT));
            }
        }
        if (castsSent != hitsSeen) {
            require(age - lastCast < 36, "Trial " + basicTrial + ": no real motion and damage for basic cast " + castsSent);
            if (castsSent == combosSeen && age - lastMotion >= 10) {
                if (healthCheck == null) healthCheck = onServer(() -> hitTarget.entity().getHealth());
                else if (healthCheck.isDone()) {
                    float health = healthCheck.join();
                    healthCheck = null;
                    if (health < targetHealth) {
                        hitsSeen++;
                        System.out.println("ARCANA_PREVIEW_BASIC_HIT chapter=" + basicSection + " trial=" + basicTrial
                                + " combo=" + (hitsSeen - 1)
                                + " target=" + hitTarget.entity().getId() + " health=" + targetHealth + "->" + health);
                        targetHealth = health;
                    }
                }
            }
        }
        if (castsSent == hitsSeen && castsSent < 4 && age >= castingFrom && age - lastMotion >= 18) {
            castsSent++;
            lastCast = age;
            leftMouse(client, InputConstants.PRESS);
            leftMouse(client, InputConstants.RELEASE);
        }
        if (hitsSeen != 4 || age - lastMotion < 38) return; // Let the real combo expire before another trial.
        var launch = finisherLaunch;
        require(launch != null && launch.count() == 1 && launch.start().count() == 1
                        && launch.start().variant() == finisherVariant && launch.tick() - launch.start().tick() == 6
                        && launch.origin().isFinite() && launch.direction().isFinite() && launch.direction().lengthSqr() > .5,
                "Finisher did not emit one real finite projectile exactly six server ticks after start: " + launch);
        System.out.println("ARCANA_PREVIEW_FINISHER_LAUNCH chapter=" + basicSection + " trial=" + basicTrial
                + " variant=" + finisherVariant + " start=" + launch.start().tick() + " release=" + launch.tick()
                + " origin=" + launch.origin() + " direction=" + launch.direction());
        if (firstPerson) {
            System.out.println("ARCANA_PREVIEW_FP_DONE casts=4 hits=4");
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            resetBasicTrial();
            begin(Phase.BASIC, null);
            return;
        }
        if (capturedFinishers.stream().noneMatch(capture -> capture.variant() == finisherVariant)) {
            capturedFinishers.add(new CapturedFinisher(finisherVariant, basicSection, launch.tick() - launch.start().tick()));
        }
        if (capturedFinishers.size() == 2) {
            writeFinishers();
            opponent = onServer(() -> {
                hitTarget.entity().discard();
                return stage.addOpponent(serverPlayer());
            });
            begin(Phase.CLASH, "clash");
            return;
        }
        require(basicTrial < MAX_BASIC_TRIALS, "Server selected only one finisher variant in " + basicTrial + " real four-hit trials");
        PreviewCapture.section(null);
        resetBasicTrial();
    }

    private void resetBasicTrial() {
        basicSection = null;
        castsSent = combosSeen = hitsSeen = lastCast = lastMotion = 0;
        finisherVariant = -1;
        finisherStart = null;
        finisherLaunch = null;
        preparingTarget = prepareTarget(hitTarget);
    }

    private void writeFinishers() throws IOException {
        var report = new StringBuilder("variant\tsection\temission_delay_ticks\n");
        for (var result : capturedFinishers) {
            report.append(result.variant()).append('\t').append(result.section()).append('\t').append(result.delay()).append('\n');
        }
        var output = Path.of(System.getProperty("arcana.preview.output"));
        Files.writeString(output.resolve("finishers.tsv"), report, StandardOpenOption.CREATE_NEW);
    }

    private void clash(Minecraft client) {
        require(ArcanaClient.worldInput(client), "Real world input became unavailable during the clash");
        timeout(70, "The real integrated clash did not complete");
        if (duel == null && opponent.isDone() && age >= 22) {
            TrainingDummy dummy = opponent.join();
            if (client.level.getEntity(dummy.getId()) instanceof TrainingDummy) {
                duel = onServer(() -> {
                    stage.startClash(serverPlayer(), dummy);
                    return null;
                });
            }
        }
        if (duel != null && duel.isDone()) duel.join();
        if (age >= 120) require(clashStarted, "The player and dummy casts never produced a server QTE prompt");
        long now = System.nanoTime();
        long elapsed = now - promptedAtNanos;
        if (heldArrow >= 0) {
            keyboard(client, InputConstants.RELEASE, heldArrow);
            heldArrow = -1;
        } else if (clashStarted && clashEnded < 0 && elapsed >= CLASH_FIRST_TAP && elapsed <= CLASH_LAST_TAP
                && now - nextTapNanos >= 0) {
            // Leave a quiet lead-in and finish so the real renderer can show both pulse and recovery.
            // Inputs still enter Minecraft's keyboard callback; only the server accepts or counts edges.
            heldArrow = ARROWS[direction];
            keyboard(client, InputConstants.PRESS, heldArrow);
            tapsThisRound++;
            totalTaps++;
            nextTapNanos = now + CLASH_TAP_INTERVAL;
        }
        if (clashEnded >= 0 && age - clashEnded >= 32) {
            require(winningMotion, "No server-authorized player strike followed the completed clash");
            var dummy = opponent.join();
            bookOpen = onServer(() -> {
                dummy.discard();
                return MagicStage.openBook(serverPlayer());
            });
            begin(Phase.BOOK_OPEN, null);
        }
    }

    private void awaitBook(Minecraft client) {
        if (bookOpen.isDone()) bookOpen.join();
        var snapshot = ArcanaClient.bookSnapshot();
        var screen = client.gui.screen();
        boolean holdingBook = client.player != null && client.player.getMainHandItem().is(SpellBook.item());
        if (!bookOpen.isDone() || !(screen instanceof SpellBookScreen) || !holdingBook || snapshot == null
                || snapshot.pageCount() < 2 || snapshot.known().size() < SpellCatalog.all().size()) {
            timeout(25, "Real spellbook did not synchronize: screen=" + screen + ", holding=" + holdingBook
                    + ", pages=" + (snapshot == null ? 0 : snapshot.pageCount())
                    + ", learned=" + (snapshot == null ? 0 : snapshot.known().size()));
            return;
        }
        chapterScreen = screen;
        beforePage = snapshot;
        bookPage = snapshot.activePage();
        bookNext(BookStep.PAGE, 24);
        System.out.println("ARCANA_PREVIEW_BOOK_OPEN learned=" + snapshot.known().size() + " page=" + (bookPage + 1)
                + " pages=" + snapshot.pageCount());
        moveCursor(client, 0, 0);
        begin(Phase.BOOK, "book");
    }

    private void book(Minecraft client) {
        require(client.gui.screen() == chapterScreen && chapterScreen instanceof SpellBookScreen,
                "Real spellbook closed before it acknowledged the preview actions");
        timeout(85, "Spellbook input or server acknowledgement timed out at " + bookStep);
        if (age < nextBookAction) return;
        var ui = ((SpellBookScreen) chapterScreen).inspection();
        var snapshot = ArcanaClient.bookSnapshot();
        require(snapshot != null, "Lost the authoritative spellbook snapshot");
        switch (bookStep) {
            case PAGE -> {
                click(client, point(bookPage + 1 < snapshot.pageCount() ? ui.loadoutNext() : ui.loadoutPrevious()));
                bookNext(BookStep.PAGE_ACK, 1);
            }
            case PAGE_ACK -> {
                if (snapshot == beforePage || snapshot.activePage() == bookPage) return;
                int expected = bookPage + 1 < beforePage.pageCount() ? bookPage + 1 : bookPage - 1;
                require(snapshot.activePage() == expected && ui.loadoutPage() == expected
                                && snapshot.slots().equals(beforePage.slots()),
                        "Native loadout page acknowledgement mismatched the request");
                bookPage = expected;
                stableBook = snapshot;
                var possible = ui.illustrations().entrySet().stream()
                        .filter(entry -> snapshot.known().contains(entry.getKey())
                                && !ui.equipped().contains(entry.getKey()) && !entry.getKey().equals(ui.selectedSpell()))
                        .sorted(Comparator.comparingInt((Map.Entry<String, SpellBookScreen.Bounds> entry) -> entry.getValue().centerY())
                                .thenComparingInt(entry -> entry.getValue().centerX()).thenComparing(Map.Entry::getKey))
                        .map(Map.Entry::getKey).limit(3).toList();
                require(!possible.isEmpty() && ui.slots().size() == SLOTS, "No selectable learned illustration or eight loadout slots");
                bookSpells = possible;
                proofSpell = bookSpells.getFirst();
                movePointer(client, point(ui.illustrations().get(proofSpell)));
                System.out.println("ARCANA_PREVIEW_BOOK_PAGE active=" + (bookPage + 1));
                bookNext(BookStep.SHORT, 20);
            }
            case SHORT -> {
                require(!proofSpell.equals(ui.selectedSpell()), "The detail was selected before the short click");
                long pressed = System.nanoTime();
                click(client, point(ui.illustrations().get(proofSpell)));
                require(System.nanoTime() - pressed < TimeUnit.MILLISECONDS.toNanos(SpellBookScreen.LONG_PRESS_MS),
                        "The short click exceeded the real long-press threshold");
                bookNext(BookStep.SHORT_CHECK, 21);
            }
            case SHORT_CHECK -> {
                require(proofSpell.equals(ui.selectedSpell()) && !ui.dragging(), "Short click did not open the correct detail");
                requireUnchangedBook(snapshot, "short click");
                System.out.println("ARCANA_PREVIEW_BOOK_SHORT detail=" + proofSpell + " unchanged=true requests=0");
                bookNext(BookStep.INVALID, 1);
            }
            case INVALID, VALID -> {
                validDrop = bookStep == BookStep.VALID;
                dragSpell = bookSpells.get(bookSlot);
                dragFrom = point(ui.illustrations().get(dragSpell));
                // (1,1) is outside the book panel and every loadout slot. Validate it against live bounds.
                dragTo = validDrop ? point(ui.slots().get(bookSlot)) : new Point(1, 1);
                if (!validDrop) require(!ui.book().contains(dragTo.x(), dragTo.y())
                                && ui.slots().stream().noneMatch(bounds -> bounds.contains(dragTo.x(), dragTo.y())),
                        "The invalid drop is not in the blank margin");
                movePointer(client, dragFrom);
                leftMouse(client, InputConstants.PRESS);
                mousePressedAt = System.nanoTime();
                bookNext(BookStep.DRAG_MOVE, 1);
                dragStartedAt = -1;
            }
            case DRAG_MOVE -> {
                if (heldMillis() <= SpellBookScreen.LONG_PRESS_MS + 55L) return;
                if (dragStartedAt < 0) dragStartedAt = age;
                double t = Math.min(1, (age - dragStartedAt + 1) / 12.0);
                movePointer(client, new Point(Math.fma(dragTo.x() - dragFrom.x(), t, dragFrom.x()),
                        Math.fma(dragTo.y() - dragFrom.y(), t, dragFrom.y())));
                if (t == 1) bookNext(BookStep.DRAG_RELEASE, 5);
            }
            case DRAG_RELEASE -> {
                require(ui.dragging() && dragSpell.equals(ui.armedSpell()), "Native held mouse motion did not drag " + dragSpell);
                requireUnchangedBook(snapshot, "hold/move before release");
                long held = heldMillis();
                require(held > SpellBookScreen.LONG_PRESS_MS, "Native drag was released too soon");
                leftMouse(client, InputConstants.RELEASE);
                System.out.println("ARCANA_PREVIEW_BOOK_DRAG spell=" + dragSpell + " valid=" + validDrop + " held_ms=" + held);
                bookNext(validDrop ? BookStep.EQUIP_ACK : BookStep.INVALID_CHECK, validDrop ? 1 : 21);
            }
            case INVALID_CHECK -> {
                require(!ui.dragging(), "Invalid native release did not reset the drag");
                requireUnchangedBook(snapshot, "invalid drop");
                System.out.println("ARCANA_PREVIEW_BOOK_INVALID unchanged=true requests=0");
                bookNext(BookStep.VALID, 1);
            }
            case EQUIP_ACK -> {
                if (snapshot == stableBook) return;
                var expected = new ArrayList<>(stableBook.slots());
                expected.set(bookPage * SLOTS + bookSlot, dragSpell);
                var request = equipObservation;
                require(!snapshot.open() && snapshot.activePage() == bookPage && snapshot.slots().equals(expected)
                                && request != null && request.count() == bookSlot + 1 && request.page() == bookPage
                                && request.slot() == bookSlot && request.spell().equals(dragSpell)
                                && !ui.dragging() && ui.equipped().get(bookSlot).equals(dragSpell),
                        "Native release did not produce exactly one valid server equip and the matching fresh snapshot: " + request);
                stableBook = snapshot;
                System.out.println("ARCANA_PREVIEW_BOOK_EQUIP_ACK page=" + (bookPage + 1) + " slot=" + (bookSlot + 1)
                        + " spell=" + dragSpell + " server_requests=" + request.count());
                bookSlot++;
                bookNext(bookSlot < bookSpells.size() ? BookStep.VALID : BookStep.KEYCAP, 16);
            }
            case KEYCAP -> {
                if (!proofSpell.equals(ui.selectedSpell())) {
                    click(client, point(ui.illustrations().get(proofSpell)));
                    bookNext(BookStep.KEYCAP, 10);
                    return;
                }
                require(ui.boundKey() == null && !ui.capturing(), "The isolated preview spell already has a binding");
                click(client, point(ui.keycap()));
                bookNext(BookStep.KEY_PRESS, 15);
            }
            case KEY_PRESS -> {
                require(ui.capturing(), "Native keycap click did not enter key capture");
                keyboard(client, InputConstants.PRESS, BINDING_KEY);
                bookNext(BookStep.KEY_RELEASE, 1);
            }
            case KEY_RELEASE -> {
                keyboard(client, InputConstants.RELEASE, BINDING_KEY);
                bookNext(BookStep.BOUND, 20);
            }
            case BOUND -> {
                require(proofSpell.equals(ui.selectedSpell()) && !ui.capturing()
                                && InputConstants.getKey(key(BINDING_KEY)).equals(ui.boundKey()),
                        "Native keyboard press did not bind the selected spell: " + ui.boundKey());
                requireUnchangedBook(snapshot, "key binding");
                System.out.println("ARCANA_PREVIEW_BOOK_BOUND spell=" + proofSpell + " key=" + ui.boundKey().getName());
                bookNext(BookStep.CLOSE, 15);
            }
            case CLOSE -> {
                requireUnchangedBook(snapshot, "before closing");
                wheelSlots = List.copyOf(ui.equipped());
                click(client, point(ui.close()));
                require(client.gui.screen() == null, "Native close click did not close the real book");
                ItemStack wand = bookOpen.join();
                wandRestore = onServer(() -> {
                    MagicStage.setHeldItem(serverPlayer(), wand);
                    return null;
                });
                begin(Phase.WHEEL_READY, null);
            }
        }
    }

    private void bookNext(BookStep step, int pauseTicks) {
        bookStep = step;
        nextBookAction = age + pauseTicks;
    }

    private void requireUnchangedBook(BookNet.Snapshot snapshot, String gesture) {
        int requests = equipObservation == null ? 0 : equipObservation.count();
        require(snapshot.equals(stableBook) && requests == bookSlot,
                "Loadout or server equip requests changed during " + gesture + ": requests=" + requests + " expected=" + bookSlot);
    }

    private long heldMillis() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - mousePressedAt); }

    private void openWheel(Minecraft client) {
        timeout(25, "Owner wand or real active-page wheel did not become available");
        if (!wandRestore.isDone()) return;
        wandRestore.join();
        if (!ArcanaClient.holdingWand(client) || !ArcanaClient.worldInput(client)) return;
        var snapshot = ArcanaClient.bookSnapshot();
        require(snapshot != null && snapshot.activePage() == bookPage && snapshot.slots()
                .subList(bookPage * SLOTS, (bookPage + 1) * SLOTS).equals(wheelSlots), "Lost the acknowledged current page before wheel open");
        keyboard(client, InputConstants.PRESS, InputConstants.KEY_R);
        require(client.gui.screen() != null && client.gui.screen().getClass().getName().equals(WHEEL),
                "The real Arcana wheel did not open from its native R binding");
        chapterScreen = client.gui.screen();
        require(chapterScreen instanceof PreviewArcanaStateMixin wheel && wheel.arcanaPreviewWheelSlots().equals(wheelSlots),
                "The real wheel roster is not the server-acknowledged current page");
        moveCursor(client, 0, 0);
        System.out.println("ARCANA_PREVIEW_WHEEL active_page=" + (bookPage + 1) + " slots=" + wheelSlots);
        begin(Phase.WHEEL, "wheel");
    }

    private void wheel(Minecraft client) {
        require(client.gui.screen() == chapterScreen, "Arcana wheel closed before releasing its binding");
        // Move only the game's software pointer. The release dead zone prevents casting a spell.
        double sweep = Math.clamp((age - 14) / 59.0, 0, 1);
        double magnitude = Math.min(Math.min(age / 12.0, (88 - age) / 14.0), 1.0);
        double radius = Math.min(chapterScreen.width, chapterScreen.height) * .29 * Math.max(0, magnitude);
        moveCursor(client, Math.sin(sweep * 5.5) * radius, -Math.cos(sweep * 5.5) * radius);
        if (!wheelIconsVerified && wheelIcons.keySet().containsAll(bookSpells)) {
            for (String spell : bookSpells) {
                var icon = wheelIcons.get(spell);
                require(icon != null && icon.equals(bookIcons.get(spell)) && client.getResourceManager().getResource(icon).isPresent(),
                        "The real wheel did not draw the very same installed illustration as the book for " + spell);
                System.out.println("ARCANA_PREVIEW_WHEEL_ICON spell=" + spell + " texture=" + icon + " shared=true");
            }
            wheelIconsVerified = true;
        }
        if (age >= 89) {
            require(wheelIconsVerified, "The real wheel did not submit all equipped spell illustrations: " + wheelIcons.keySet());
            keyboard(client, InputConstants.RELEASE, InputConstants.KEY_R);
            require(client.gui.screen() == null, "The real Arcana wheel did not close on release");
            opponent = onServer(() -> stage.addOpponent(serverPlayer()));
            begin(Phase.CANCEL, "cancel");
        }
    }

    private void cancel(Minecraft client) {
        require(ArcanaClient.worldInput(client), "Real world input became unavailable during basic cancellation");
        timeout(25, "No real head-on basic projectile cancellation");
        if (cancelCast == null && opponent.isDone() && age >= 24) {
            TrainingDummy dummy = opponent.join();
            if (client.level.getEntity(dummy.getId()) instanceof TrainingDummy) {
                cancelDummyId = dummy.getId();
                cancelCast = onServer(() -> {
                    var player = serverPlayer();
                    cancelLevel = player.level();
                    stage.startCancel(player, dummy);
                    return null;
                });
            }
        }
        if (cancelCast != null && cancelCast.isDone()) cancelCast.join();
        CancelObservation observed = cancellation;
        if (observed == null) return;
        require(observed.count() == 1 && observed.point().distanceToSqr(stage.cancelMark()) < 2.5 * 2.5
                && observed.direction().isFinite() && observed.direction().lengthSqr() > .5,
                "Expected one real cancellation at mid-lane, got " + observed);
        if (cancelSeenAt < 0) {
            cancelSeenAt = age;
            System.out.println("ARCANA_PREVIEW_BASIC_CANCEL tick=" + observed.tick() + " point=" + observed.point());
        }
        if (age - cancelSeenAt >= 22) {
            require(cancelPlayerMotion && cancelDummyMotion, "Either opposing caster lacked a real basic Motion");
            finish(null);
        }
    }

    /** The observation hooks do not change the server decision, clock, or projectile. */
    public static void observeFinisherDecision(UUID owner, int duration, int variant) {
        var director = instance;
        if (director != null && director.basicPhase() && owner.equals(director.owner) && duration > 0) {
            director.serverFinisherVariant = variant;
        }
    }

    public static void observeFinisherStart(UUID owner, int entity, ServerLevel level, long tick) {
        var director = instance;
        if (director == null || !director.basicPhase() || !owner.equals(director.owner)) return;
        var last = director.finisherStart;
        director.finisherStart = new FinisherStart(level, entity, director.serverFinisherVariant, tick,
                last == null ? 1 : last.count() + 1);
        director.serverFinisherVariant = -1;
    }

    public static void observeFinisherLaunch(UUID owner, int entity, ServerLevel level, long tick, Vec3 start, Vec3 look) {
        var director = instance;
        if (director == null || !director.basicPhase() || !owner.equals(director.owner)) return;
        var reservation = director.finisherStart;
        if (reservation == null || reservation.level() != level || reservation.entity() != entity) return;
        var last = director.finisherLaunch;
        director.finisherLaunch = new FinisherLaunch(reservation, tick, start, look, last == null ? 1 : last.count() + 1);
    }

    public static void observeFinisherMotion(int entity, int duration, int variant) {
        var director = instance;
        var player = Minecraft.getInstance().player;
        if (director == null || !director.basicPhase() || player == null || entity != player.getId()) return;
        if (duration != 8 || variant < 0 || variant > 1 || director.combosSeen != 3 || director.castsSent != 4) {
            director.finish("Unexpected real finisher motion: trial=" + director.basicTrial
                    + " duration=" + duration + " variant=" + variant + " combo=" + director.combosSeen);
            return;
        }
        director.finisherVariant = variant;
        director.combosSeen++;
        director.lastMotion = director.age;
        if (director.phase == Phase.FIRST_PERSON) System.out.println("ARCANA_PREVIEW_FP_CAST combo=3");
        System.out.println("ARCANA_PREVIEW_FINISHER_MOTION chapter=" + director.basicSection + " trial=" + director.basicTrial
                + " combo=3 variant=" + variant + " ticks=" + duration + " entity=" + entity);
    }

    public static void observeIllustration(Identifier texture, int width, int height) {
        var director = instance;
        String prefix = "textures/gui/spells/";
        String path = texture.getPath();
        if (director == null || width <= 0 || height <= 0 || !texture.getNamespace().equals("arcana_client")
                || !path.startsWith(prefix) || !path.endsWith(".png")) return;
        if (director.phase != Phase.BOOK && director.phase != Phase.WHEEL) return;
        Screen screen = Minecraft.getInstance().gui.screen();
        if (screen == null || screen != director.chapterScreen) return;
        String spell = path.substring(prefix.length(), path.length() - 4);
        if (director.phase == Phase.BOOK && screen instanceof SpellBookScreen) director.bookIcons.put(spell, texture);
        if (director.phase == Phase.WHEEL && screen.getClass().getName().equals(WHEEL)) director.wheelIcons.put(spell, texture);
    }

    public static void observeBookEquip(UUID owner, BookNet.Equip request) {
        var director = instance;
        if (director == null || director.phase != Phase.BOOK || !owner.equals(director.owner)) return;
        var last = director.equipObservation;
        director.equipObservation = new EquipObservation(request.page(), request.slot(), request.spell(),
                last == null ? 1 : last.count() + 1);
    }

    /** Called by a required, observation-only Mixin on the integrated server thread. */
    public static void observeBasicCancel(ServerLevel level, Vec3 point, Vec3 direction) {
        var director = instance;
        if (director == null || director.cancelLevel != level) return;
        var last = director.cancellation;
        director.cancellation = new CancelObservation(point, direction, level.getGameTime(), last == null ? 1 : last.count() + 1);
    }

    public static void observeMotion(int entity, String id, int duration, int combo) {
        var director = instance;
        if (director == null || duration <= 0) return;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        if (director.phase == Phase.SPELLS && entity == player.getId()) director.spellTakes.motion(id, duration, combo);
        if (director.basicPhase() && entity == player.getId() && id.equals("basic")) {
            if (combo < 0 || combo >= 3 || combo != director.combosSeen || director.combosSeen >= director.castsSent) {
                director.finish("Unexpected real basic Motion combo " + combo + ", expected " + director.combosSeen);
                return;
            }
            director.combosSeen++;
            director.lastMotion = director.age;
            if (director.phase == Phase.FIRST_PERSON) System.out.println("ARCANA_PREVIEW_FP_CAST combo=" + combo);
            System.out.println("ARCANA_PREVIEW_MOTION chapter=" + director.basicSection + " combo=" + combo
                    + " ticks=" + duration + " entity=" + entity);
        } else if (director.phase == Phase.CLASH) {
            if (director.clashEnded >= 0 && entity == player.getId() && id.equals(MagicStage.DUEL_SPELL)) director.winningMotion = true;
            System.out.println("ARCANA_PREVIEW_MOTION chapter=clash spell=" + id + " ticks=" + duration + " entity=" + entity);
        } else if (director.phase == Phase.CANCEL && id.equals("basic")) {
            if (entity == player.getId()) director.cancelPlayerMotion = true;
            if (entity == director.cancelDummyId) director.cancelDummyMotion = true;
            System.out.println("ARCANA_PREVIEW_MOTION chapter=cancel combo=" + combo + " ticks=" + duration + " entity=" + entity);
        }
    }

    /** A read-only tap on completed server-side transitions, before the prompt packet is sent. */
    public static void observeClashWindow(Object rounds, int previous, int next, boolean finished, long nanos) {
        var director = instance;
        if (director == null || director.phase != Phase.CLASH) return;
        if (previous == -1 && director.serverClashRounds == null) director.serverClashRounds = rounds;
        if (director.serverClashRounds == rounds) director.clashWindows.add(new ClashWindow(previous, next, finished, nanos));
    }

    /** Called after the production QTE ring and keycap issue their draw commands. */
    public static void observeClashHud(int key, float remaining, float flash) {
        var director = instance;
        if (director == null || director.phase != Phase.CLASH || director.clashEnded >= 0 || director.clashRender == null) return;
        director.clashRender.sample(key, director.direction, remaining, flash, director.tapsThisRound > 0);
    }

    private boolean verifyClashWindow(int endedRound, int next, boolean finished) {
        var window = clashWindows.poll();
        if (window == null || window.round() != endedRound || window.next() != next || window.finished() != finished) {
            finish("QTE server transition does not match the real prompt: previous=" + endedRound + " next=" + next + " got=" + window);
            return false;
        }
        if (endedRound < 0) return window.nanos() == 0;
        if (window.nanos() < CLASH_WINDOW_NANOS || window.nanos() > CLASH_WINDOW_NANOS + TimeUnit.MILLISECONDS.toNanos(750)) {
            finish("QTE did not settle after a three-second server window: " + window);
            return false;
        }
        if (clashRender == null || !clashRender.valid()) {
            finish("QTE countdown/pulse was not observed in the production renderer: round=" + endedRound + " " + clashRender);
            return false;
        }
        System.out.println("ARCANA_PREVIEW_QTE_WINDOW round=" + endedRound + " server_nanos=" + window.nanos());
        System.out.println("ARCANA_PREVIEW_QTE_HUD round=" + endedRound + " " + clashRender);
        return true;
    }

    public static void observePrompt(long match, int round, int key, int remaining, float progress, boolean active) {
        var director = instance;
        if (director == null || director.phase != Phase.CLASH) return;
        if (!active) {
            if (!director.clashStarted || director.clashMatch != match || director.clashEnded >= 0) return;
            if (progress != 1.0f || director.tapsThisRound < 2 || round != director.round) {
                director.finish("Native clash ended without beating the dummy (taps=" + director.totalTaps + ", progress=" + progress + ")");
                return;
            }
            if (!director.verifyClashWindow(round, round, true)) return;
            director.clashEnded = director.age;
            System.out.println("ARCANA_PREVIEW_QTE_COMPLETE match=" + match + " rounds=" + (round + 1)
                    + " taps=" + director.totalTaps + " progress=" + progress);
            return;
        }
        if (director.clashStarted && match == director.clashMatch && round == director.round) return;
        if (director.clashEnded >= 0 || director.clashStarted && match != director.clashMatch || key < 0 || key >= ARROWS.length
                || remaining != 60 || round != director.round + 1 || director.clashStarted && director.tapsThisRound < 2) {
            director.finish("Invalid native QTE prompt: match=" + match + " round=" + round + " remaining=" + remaining);
            return;
        }
        if (!director.verifyClashWindow(director.round, round, false)) return;
        if (director.clashStarted) {
            System.out.println("ARCANA_PREVIEW_QTE_ROUND match=" + match + " round=" + director.round
                    + " taps=" + director.tapsThisRound + " server_progress=" + progress);
        }
        director.clashStarted = true;
        director.clashMatch = match;
        director.round = round;
        director.direction = key;
        director.promptedAtNanos = director.nextTapNanos = System.nanoTime();
        director.tapsThisRound = 0;
        director.clashRender = new ClashRender();
        System.out.println("ARCANA_PREVIEW_QTE_PROMPT match=" + match + " round=" + round + " direction=" + key + " ticks=" + remaining);
    }

    static SpellTakes activeSpellTakes() {
        var director = instance;
        return director != null && director.phase == Phase.SPELLS ? director.spellTakes : null;
    }

    public record CameraShot(Vec3 position, float yaw, float pitch) { }

    public static CameraShot cameraShot(float partialTick) {
        var director = instance;
        if (director == null) return null;
        if (director.phase == Phase.RIDING) return director.riding.camera(partialTick);
        if (director.stage == null) return null;
        Vec3 eye;
        Vec3 target;
        var stage = director.stage;
        if (director.phase == Phase.SPELLS) {
            String spell = director.spellTakes.currentSpell();
            if ("periculum".equals(spell)) {
                eye = stage.point(21, 15, 4);
                target = stage.point(.5, 14, 3.5);
            } else if ("protego_totalum".equals(spell)) {
                eye = stage.point(9, 10, 8);
                target = stage.point(.5, .75, 3.5);
            } else {
                eye = stage.point(6, 5, 5);
                target = stage.point(.25, 2.15, -.65);
            }
        } else if (director.phase == Phase.BASIC) {
            eye = stage.point(3.65, 3.03, 7.85);
            target = stage.point(.25, 2.13, .15);
        } else if (director.phase == Phase.CLASH) {
            double glide = Math.clamp((director.age + partialTick) / 300.0, 0, 1);
            eye = stage.point(7.65 + glide * .83, 3.05 + glide * .20, -.2 - glide * 1.65);
            target = stage.point(.55, 2.15, -3.0);
        } else if (director.phase == Phase.CANCEL) {
            eye = stage.point(8.25, 3.35, -2.5);
            target = stage.point(.5, 2.35, -3.0);
        } else return null;
        Vec3 delta = target.subtract(eye);
        return new CameraShot(eye, (float) Math.toDegrees(Math.atan2(-delta.x, delta.z)),
                (float) -Math.toDegrees(Math.atan2(delta.y, Math.hypot(delta.x, delta.z))));
    }

    private void begin(Phase next, String chapter) {
        phase = next;
        age = 0;
        phaseStart = System.nanoTime();
        PreviewCapture.section(chapter);
        if (chapter != null) System.out.println("ARCANA_PREVIEW_SECTION " + chapter);
    }

    private void finish(String error) {
        if (phase == Phase.FLUSH || phase == Phase.STOPPED) return;
        if (riding != null) riding.close(Minecraft.getInstance());
        failure = error;
        cancelLevel = null;
        begin(Phase.FLUSH, null);
        PreviewCapture.finish();
    }

    private void flush(Minecraft client) {
        if (PreviewCapture.flushed()) stop(client, failure);
        else if (elapsedSeconds() >= 20) stop(client, "Timed out waiting for the final renderer capture to flush");
    }

    private void stop(Minecraft client, String error) {
        phase = Phase.STOPPED;
        if (error == null) System.out.println("ARCANA_PREVIEW_COMPLETE");
        else System.err.println("ARCANA_PREVIEW_FAILED " + error);
        client.stop();
    }

    private <T> CompletableFuture<T> onServer(Callable<T> action) {
        var result = new CompletableFuture<T>();
        server.execute(() -> {
            try { result.complete(action.call()); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    private ServerPlayer serverPlayer() {
        var player = server.getPlayerList().getPlayer(owner);
        require(player != null && !player.hasDisconnected() && !server.isPublished(), "Local integrated owner is no longer connected");
        return player;
    }

    private static void press(Minecraft client, Screen screen, String translationKey) {
        for (var child : screen.children()) {
            if (child instanceof Button button && button.active && button.getMessage().getContents() instanceof TranslatableContents text
                    && text.getKey().equals(translationKey)) {
                click(client, new Point(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0));
                return;
            }
        }
        throw new IllegalStateException("Missing expected native preview-world button: " + translationKey);
    }

    private static KeyEvent key(int key) { return new KeyEvent(key, 0, 0); }

    private static void keyboard(Minecraft client, int action, int key) {
        client.keyboardHandler.keyPress(client.getWindow().handle(), action, key(key));
    }

    private static Point point(SpellBookScreen.Bounds bounds) {
        require(bounds != null && bounds.width() > 0 && bounds.height() > 0, "Missing native spellbook hitbox");
        return new Point(bounds.centerX(), bounds.centerY());
    }

    private static void click(Minecraft client, Point at) {
        movePointer(client, at);
        leftMouse(client, InputConstants.PRESS);
        leftMouse(client, InputConstants.RELEASE);
    }

    private static void leftMouse(Minecraft client, int action) {
        client.mouseHandler.onButton(client.getWindow().handle(), new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0), action);
    }

    private static void moveCursor(Minecraft client, double dx, double dy) {
        var window = client.getWindow();
        movePointer(client, new Point(window.getGuiScaledWidth() / 2 + dx, window.getGuiScaledHeight() / 2 + dy));
    }

    private static void movePointer(Minecraft client, Point at) {
        var window = client.getWindow();
        client.mouseHandler.onMove(window.handle(), at.x() * window.getScreenWidth() / window.getGuiScaledWidth(),
                at.y() * window.getScreenHeight() / window.getGuiScaledHeight(), 0, 0);
        // 26.3 dispatches Screen.mouseMoved/mouseDragged from this native accumulator, not onMove itself.
        client.mouseHandler.handleAccumulatedMovement();
    }

    private long elapsedSeconds() { return TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - phaseStart); }
    private void timeout(long seconds, String reason) { require(elapsedSeconds() < seconds, reason); }
    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
