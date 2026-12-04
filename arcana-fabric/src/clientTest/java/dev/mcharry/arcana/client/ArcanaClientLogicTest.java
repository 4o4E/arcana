package dev.mcharry.arcana.client;

import dev.mcharry.arcana.client.book.WheelPage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

/** Smoke test for the client wheel, packaged art, motion catalog and clash bookkeeping. */
public final class ArcanaClientLogicTest {
    private static final Pattern SPELL_ID = Pattern.compile("\\\"key\\.arcana_client\\.spell\\.([a-z_]+)\\\"\\s*:\\s*\\\"[^\\\"]+\\\"");
    private static final Pattern SPELL_EFFECT = Pattern.compile("\\\"arcana_client\\.spell\\.effect\\.([a-z_]+)\\\"\\s*:\\s*\\\"[^\\\"]+\\\"");

    public static void main(String[] args) throws Exception {
        verifyWheel();
        Path project = Path.of(args[0]);
        verifyGestures(project);
        verifyBookArt(project, Path.of(args[1]));
        verifyMotionTimeline();
        verifyClash();
        verifyHudHints();
        System.out.println("Arcana client wheel, book art, localization, motion, clash and HUD checks passed");
    }

    private static void verifyHudHints() {
        var hud = new HudHints();
        hud.update("准备续伤", true, 0);
        hud.update("正在引导", true, 8);
        hud.update("护盾挡下魔法", false, 10);
        hud.update("护盾挡下魔法", false, 40);
        check(hud.visible(59.5f).equals("护盾挡下魔法"), "event temporarily takes the hint line");
        check(hud.visible(60).equals("正在引导"), "duplicate events do not move the expiry or discard focus");
        hud.update("", true, 61);
        check(hud.visible(61).isEmpty(), "ending focus clears only its own line");
        hud.update("蓝量不足", false, 65);
        hud.clear();
        check(hud.visible(0).isEmpty() && hud.visible(90).isEmpty(), "world changes clear transient and persistent hints");
    }

    private static void verifyWheel() {
        var flat = new ArrayList<>(List.of("stupefy", "", "", "", "", "", "lumos", "",
                "", "nox", "", "", "", "", "", "protego"));
        var first = WheelPage.slots(flat, 0);
        var second = WheelPage.slots(flat, 1);
        check(first.equals(List.of("stupefy", "", "", "", "", "", "lumos", "")), "first wheel page preserves gaps");
        check(second.equals(List.of("", "nox", "", "", "", "", "", "protego")), "only the active page supplies wheel slots");
        flat.set(0, "accio");
        check(first.getFirst().equals("stupefy"), "the wheel retains slot identity while held across updates");
        var empty = WheelPage.slots(flat, 2);
        check(empty.size() == 8 && empty.stream().allMatch(String::isEmpty), "unsynced page still has eight empty slots");

        for (int height : new int[] {180, 240, 400, 720}) {
            var layout = new WheelLayout(WheelPage.SIZE, 360, height);
            check(layout.rings() == 1 && layout.count(0) == 8, "wheel shows one ring of eight positions");
            check(layout.hit(0, 0) == -1, "wheel center cancels");
            check(layout.hit(0, -layout.deadRadius() * .95) == -1, "whole dead zone cancels");
            for (int slot = 0; slot < WheelPage.SIZE; slot++) {
                double angle = WheelLayout.angle(slot, WheelPage.SIZE);
                double radius = layout.radius(0);
                int x = (int) Math.round(Math.sin(angle) * radius);
                int y = (int) Math.round(-Math.cos(angle) * radius);
                check(layout.hit(x, y) == slot, "each chip has a stable selectable position even when empty");
            }
        }
    }

    private static void verifyGestures(Path project) throws Exception {
        check(SpellMotionCatalog.SPELLS.size() == 44, "44 spell gestures");
        var paths = new HashSet<SpellMotionCatalog.Gesture>();
        var releasePoses = new HashSet<SpellMotionCatalog.Pose>();
        for (var spell : SpellMotionCatalog.SPELLS.values()) {
            var gesture = spell.gesture();
            check(gesture == SpellMotionCatalog.gesture(spell.id(), -1), "wire id selects the gesture");
            check(paths.add(gesture), "each spell has its own authored path");
            check(releasePoses.add(gesture.strike()), "each spell has a distinct release pose");
            check(gesture.sample(0).equals(SpellMotionCatalog.Pose.IDLE)
                    && gesture.sample(1).equals(SpellMotionCatalog.Pose.IDLE), "no animation snap at rest");
            check(gesture.sample(gesture.release()).equals(gesture.strike()), "reaches spell release pose");
        }
        var combos = new HashSet<SpellMotionCatalog.Gesture>();
        for (int combo = 0; combo < 4; combo++) {
            var gesture = SpellMotionCatalog.gesture("ignored-for-basic", combo);
            check(gesture != null && combos.add(gesture) && !paths.contains(gesture), "distinct server combo " + combo);
        }
        check(SpellMotionCatalog.gesture("basic", 4) == null && SpellMotionCatalog.gesture("unknown", -1) == null,
                "invalid motion identifiers do not animate");
        var resource = project.resolve("src/client/resources/assets/arcana_client/lang");
        for (String lang : List.of("en_us", "zh_cn")) {
            var text = Files.readString(resource.resolve(lang + ".json"));
            var matcher = SPELL_ID.matcher(text);
            var ids = new LinkedHashSet<String>();
            while (matcher.find()) check(ids.add(matcher.group(1)), "unique translation: " + lang);
            check(ids.equals(SpellMotionCatalog.SPELLS.keySet()), "every spell name localized in " + lang);
            var descriptions = new HashSet<String>();
            var effects = SPELL_EFFECT.matcher(text);
            while (effects.find()) check(descriptions.add(effects.group(1)), "unique spell description: " + lang);
            check(descriptions.equals(ids), "every spell effect described in " + lang);
            for (String key : List.of("key.category.arcana_client.spells", "key.arcana_client.wheel",
                    "key.arcana_client.next_page", "arcana_client.book.title", "arcana_client.book.capture",
                    "arcana_client.wheel.empty_slot")) {
                check(text.contains("\"" + key + "\""), key + " localized in " + lang);
            }
        }
    }

    private static void verifyBookArt(Path project, Path release) throws Exception {
        String gui = "assets/arcana_client/textures/gui/";
        String icons = gui + "spells/";
        String book = gui + "spellbook/";
        Path resources = project.resolve("src/client/resources");
        var hashes = new HashSet<String>();
        var digest = MessageDigest.getInstance("SHA-256");
        try (var jar = new ZipFile(release.toFile())) {
            var packaged = new HashSet<String>();
            for (var entry : jar.stream().toList()) {
                String name = entry.getName();
                if (name.startsWith(icons) && name.endsWith(".png")) {
                    check(packaged.add(name.substring(icons.length(), name.length() - 4)), "duplicate icon: " + name);
                }
            }
            var missing = new HashSet<>(SpellMotionCatalog.SPELLS.keySet());
            missing.removeAll(packaged);
            var unexpected = new HashSet<>(packaged);
            unexpected.removeAll(SpellMotionCatalog.SPELLS.keySet());
            check(missing.isEmpty() && unexpected.isEmpty(), "spell icons: missing=" + missing + ", unexpected=" + unexpected);
            for (String id : SpellMotionCatalog.SPELLS.keySet()) {
                String asset = icons + id + ".png";
                byte[] png = verifyPng(jar, resources, asset, 64, 64);
                check(hashes.add(HexFormat.of().formatHex(digest.digest(png))), "copied spell illustration: " + asset);
            }
            verifyPng(jar, resources, book + "book.png", 1024, 600);
            for (String control : List.of("keycap", "clear", "slot", "slot_selected", "previous", "next")) {
                verifyPng(jar, resources, book + control + ".png", 64, 64);
            }
        }
    }

    private static byte[] verifyPng(ZipFile jar, Path resources, String asset, int width, int height) throws Exception {
        var entry = jar.getEntry(asset);
        check(entry != null && !entry.isDirectory(), "missing GUI texture: " + asset);
        byte[] png;
        try (var input = jar.getInputStream(entry)) {
            png = input.readAllBytes();
        }
        check(Arrays.equals(png, Files.readAllBytes(resources.resolve(asset))), "stale packaged texture: " + asset);
        var image = ImageIO.read(new ByteArrayInputStream(png));
        check(image != null && image.getWidth() == width && image.getHeight() == height, "wrong texture size: " + asset);
        var pixels = image.getRGB(0, 0, width, height, null, 0, width);
        int visible = 0;
        for (int pixel : pixels) if ((pixel >>> 24) >= 64) visible++;
        check(visible > width * height / 20, "blank GUI texture: " + asset);
        return png;
    }

    private static void verifyMotionTimeline() {
        ClientMotion.clear();
        check(ClientMotion.progress(17, 0, 0) == -1, "idle entity");
        ClientMotion.receive(17, "stupefy", 8, -1, 10, .5f);
        check(ClientMotion.progress(17, 10, .5f) == 0, "server motion starts at packet receipt");
        check(ClientMotion.progress(17, 14, .5f) == .5f, "duration measured in supplied ticks");
        check(ClientMotion.sample(18, 14, .5f) == null, "motion is isolated per entity");
        ClientMotion.receive(17, "basic", 6, 2, 15, .5f);
        check(ClientMotion.sample(17, 17, .5f).equals(SpellMotionCatalog.gesture("basic", 2).sample(2f / 6)),
                "new server combo replaces prior spell");
        check(ClientMotion.progress(17, 21, .5f) == -1, "motion expires on its exact deadline");
        ClientMotion.expire(22);
        ClientMotion.receive(23, "crucio", 20, -1, 30, 0);
        ClientMotion.receive(23, "crucio", 0, -1, 31, 0);
        check(ClientMotion.sample(23, 31, 0) == null, "zero-tick packet stops an active motion");
        ClientMotion.clear();
    }

    private static void verifyClash() {
        var clash = new ClashPrompt();
        check(clash.edge(0, true) == null && clash.key() < 0, "no clash input outside a match");
        clash.update(7, 0, 2, 60, -.5f, true, 7);
        check(clash.active() && clash.key() == 2, "use the server's arrow");
        check(clash.edge(2, false) == null && clash.edge(4, true) == null, "drop stray releases and non-arrows");
        check(new ClashPrompt.Edge(7, 0, 2, 1, true).equals(clash.edge(2, true)), "emit first down edge");
        check(clash.edge(2, true) == null, "a down while held is not an edge");
        clash.update(7, 0, 2, 60, -.5f, true, 11);
        check(clash.key() == 2 && clash.edge(2, true) == null, "refresh preserves arrow and held state");
        check(new ClashPrompt.Edge(7, 0, 2, 2, false).equals(clash.edge(2, false)), "emit one matching release");
        check(clash.edge(2, false) == null, "ignore a duplicate release");
        check(new ClashPrompt.Edge(7, 0, 2, 3, true).equals(clash.edge(2, true)), "allow a second tap for the same arrow");
        check(new ClashPrompt.Edge(7, 0, 3, 4, true).equals(clash.edge(3, true)), "track the physical state of other directions");
        clash.update(7, 1, 3, 60, .5f, true, 70);
        check(clash.key() == 3 && clash.edge(3, true) == null, "a key held across the rollover does not press the new arrow");
        check(new ClashPrompt.Edge(7, 1, 3, 5, false).equals(clash.edge(3, false)), "release uses the current round");
        check(new ClashPrompt.Edge(7, 1, 3, 6, true).equals(clash.edge(3, true)), "next round keeps increasing sequence");
        clash.update(6, 0, 0, 0, 0, false, 72);
        clash.update(7, 0, 2, 60, 0, true, 72);
        check(clash.active() && clash.key() == 3, "ignore unrelated close and stale round");
        clash.update(7, 1, 3, 0, 0, false, 75);
        check(!clash.active() && clash.key() < 0 && clash.edge(3, true) == null, "server end clears the prompt");
        clash.update(8, 0, 3, 60, 0, true, 80);
        check(new ClashPrompt.Edge(8, 0, 3, 1, true).equals(clash.edge(3, true)), "new match starts with fresh edges");
        ClashHudRegression.verify();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
