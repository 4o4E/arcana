package dev.mcharry.arcana.decor.migration;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

/** Runs as a normal Java main; no server or world startup. */
public final class HubBlockMigrationRegression {
    private static final String HEADER = "# arcana-hub-blocks-v1\n";
    private static final String A = "-1\t-2\t-4\tminecraft:stone\tarcana:hub_block/test\t";
    private static final String B = "0\t0\t0\tminecraft:stone\tarcana:decor/test\t";

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("arcana-hub-block-test-", ".tsv.gz");
        try {
            var data = read(file, HEADER + A + "0:16,4095:1\n" + B + "2048:1\n", 18);
            require(data.size() == 2 && data.getFirst().cx() == -1 && data.getFirst().cz() == -2, "chunk grouping");
            var row = data.getFirst().rows().getFirst();
            require(row.sy() == -4 && row.source().equals("minecraft:stone") && row.target().equals("arcana:hub_block/test"),
                    "row fields");
            require(HubBlockPlan.start(row.runs()[1]) == 4095 && HubBlockPlan.end(row.runs()[1]) == 4096, "run boundary");
            require(read(file, HEADER + A + "0:4096", 4096).size() == 1, "full section and no terminal newline");
            require(read(file, (HEADER + A + "1:1\n").replace("\n", "\r\n"), 1).size() == 1, "CRLF");

            reject(() -> read(file, "# wrong-header\n" + A + "0:1\n", 1), "expected header");
            reject(() -> read(file, HEADER + A + "0:1\tx\n", 1), "six tab-separated columns");
            reject(() -> read(file, HEADER + A.replace("minecraft:", "other:") + "0:1\n", 1), "source must be");
            reject(() -> read(file, HEADER + A.replace("hub_block/", "other/") + "0:1\n", 1), "target must use");
            reject(() -> read(file, HEADER + A + "4095:2\n", 2), "outside section");
            reject(() -> read(file, HEADER + A + "0:0\n", 1), "outside section");
            reject(() -> read(file, HEADER + A + "0:+1\n", 1), "invalid integer");
            reject(() -> read(file, HEADER + A + "0:1,\n", 1), "start:length");
            reject(() -> read(file, HEADER + A + "0:2,1:1\n", 3), "overlapping");
            reject(() -> read(file, HEADER + A + "0:2\n" + A + "1:1\n", 3), "overlapping");
            reject(() -> read(file, HEADER + A + "0:1\n" + B + "0:1\n" + A + "1:1\n", 3), "must be adjacent");
            reject(() -> read(file, HEADER + A + "0:1\n", 2), "contains 1 positions");
            reject(() -> read(file, HEADER + A + "0:2\n", 1), "more than expected");
            reject(() -> read(file, HEADER + A.replace("\t-4\t", "\t-5\t") + "0:1\n", 1), "invalid chunk or section");
            reject(() -> read(file, HEADER + A.replace("-1\t", "1875000\t") + "0:1\n", 1), "invalid chunk or section");
            reject(() -> HubBlockPlan.Args.parse("relative.gz", "1", "0".repeat(64)), "absolute");
            reject(() -> HubBlockPlan.Args.parse(file.toString(), "0", "0".repeat(64)), "expected must be");
            reject(() -> HubBlockPlan.read(new HubBlockPlan.Args(file, 1, "0".repeat(64)), -4, 19, state -> state), "SHA-256 mismatch");

            byte[] damaged = archive(HEADER + A + "0:1\n");
            damaged[damaged.length - 8] ^= 1;
            Files.write(file, damaged);
            reject(() -> HubBlockPlan.read(new HubBlockPlan.Args(file, 1, sha256(damaged)), -4, 19, state -> state), "Corrupt GZIP trailer");
            System.out.println("Hub migration plan regression passed");
        } finally {
            Files.deleteIfExists(file);
        }

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        require(HubPhysicalMigration.exactState("minecraft:stone") == Blocks.STONE.defaultBlockState(), "canonical stone");
        require(HubPhysicalMigration.exactState("minecraft:oak_log[axis=y]") == Blocks.OAK_LOG.defaultBlockState(), "explicit default");
        var note = "minecraft:note_block[instrument=harp,note=0,powered=false]";
        require(HubPhysicalMigration.exactState(note) == Blocks.NOTE_BLOCK.defaultBlockState(), "canonical property order");
        reject(() -> HubPhysicalMigration.exactState("minecraft:oak_log"), "not canonical");
        reject(() -> HubPhysicalMigration.exactState("minecraft:note_block[note=0,instrument=harp,powered=false]"), "not canonical");
        reject(() -> HubPhysicalMigration.exactState("minecraft:stone[]"), "not canonical");
        reject(() -> HubPhysicalMigration.exactState("minecraft:stone{}"), "not canonical");
        reject(() -> HubPhysicalMigration.exactState("minecraft:chest[facing=north,type=single,waterlogged=false]"), "block-entity-capable");
        System.out.println("Hub migration 26.3 exact state regression passed");
    }

    private static java.util.List<HubBlockPlan.Group<String>> read(Path file, String text, int expected) throws Exception {
        byte[] compressed = archive(text);
        Files.write(file, compressed);
        return HubBlockPlan.read(new HubBlockPlan.Args(file, expected, sha256(compressed)), -4, 19, state -> state);
    }

    private static byte[] archive(String text) throws Exception {
        var compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) { gzip.write(text.getBytes(StandardCharsets.UTF_8)); }
        return compressed.toByteArray();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void reject(Checked action, String message) throws Exception {
        try {
            action.run();
        } catch (Exception expected) {
            if (expected.getMessage() != null && expected.getMessage().contains(message)) return;
            throw new AssertionError("expected rejection containing: " + message, expected);
        }
        throw new AssertionError("missing rejection: " + message);
    }

    private interface Checked { void run() throws Exception; }
}
