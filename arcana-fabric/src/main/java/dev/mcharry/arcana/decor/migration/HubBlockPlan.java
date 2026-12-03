package dev.mcharry.arcana.decor.migration;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Bounded, checksum-verified input, independent of the server's chunk I/O. */
final class HubBlockPlan {
    static final String HEADER = "# arcana-hub-blocks-v1";
    static final int MAX_BLOCKS = 32_000_000;
    private static final int MAX_GZIP = 64 * 1024 * 1024;
    private static final int MAX_TEXT = 256 * 1024 * 1024;
    private static final int MAX_LINE = 65_536;
    private static final int MAX_GROUPS = 100_000;
    private static final int MAX_ROWS = 1_000_000;
    private static final int MAX_RUNS = 12_000_000;
    private static final int MAX_STATES = 65_536;
    private static final int SECTION_SIZE = 4096;
    // Minecraft's absolute horizontal coordinate limit is exclusive on +X/+Z.
    private static final int CHUNK_LIMIT = 1_875_000;

    record Args(Path path, int expected, String sha256) {
        static Args parse(String path, String expected, String sha256) {
            if (path == null || expected == null || sha256 == null) {
                throw invalid("plan, expected and sha256 must all be supplied");
            }
            Path file = Path.of(path);
            if (!file.isAbsolute()) throw invalid("plan path must be absolute");
            int count = integer(expected);
            if (count < 1 || count > MAX_BLOCKS) throw invalid("expected must be 1.." + MAX_BLOCKS);
            if (!sha256.matches("[0-9a-fA-F]{64}")) throw invalid("sha256 must be 64 hex digits");
            return new Args(file, count, sha256.toLowerCase(java.util.Locale.ROOT));
        }
    }

    record Group<S>(int cx, int cz, List<Row<S>> rows) {}
    record Row<S>(int sy, S source, S target, int[] runs) {}

    @FunctionalInterface
    interface StateResolver<S> {
        S resolve(String state) throws Exception;
    }

    static <S> List<Group<S>> read(Args args, int minSection, int maxSection, StateResolver<S> stateResolver)
            throws IOException {
        if (!Files.isRegularFile(args.path()) || Files.size(args.path()) > MAX_GZIP) {
            throw invalid("plan must be a regular gzip file no larger than " + MAX_GZIP + " bytes");
        }
        byte[] bytes;
        try (var stream = Files.newInputStream(args.path())) {
            bytes = stream.readNBytes(MAX_GZIP + 1);
        }
        if (bytes.length > MAX_GZIP) throw invalid("plan exceeds compressed size limit");
        if (!checksum(bytes).equals(args.sha256())) throw invalid("gzip SHA-256 mismatch");

        // Parse the same immutable bytes we hashed, including the gzip CRC, before any world write.
        var decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new ByteArrayInputStream(bytes), 64 * 1024), decoder), 64 * 1024)) {
            return parse(reader, args.expected(), minSection, maxSection, stateResolver);
        }
    }

    private static String checksum(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static <S> List<Group<S>> parse(BufferedReader reader, int expected, int minSection, int maxSection,
                                            StateResolver<S> stateResolver) throws IOException {
        if (!HEADER.equals(line(reader))) throw invalid("expected header " + HEADER);
        var groups = new ArrayList<Group<S>>();
        var seenChunks = new HashSet<Long>();
        var occupied = new HashMap<Integer, BitSet>();
        var states = new HashMap<String, S>();
        Group<S> current = null;
        int count = 0, totalRuns = 0, lineNumber = 1, textSize = HEADER.length() + 1;
        for (String line; (line = line(reader)) != null;) {
            ++lineNumber;
            try {
                if (lineNumber > MAX_ROWS + 1 || (textSize += line.length() + 1) > MAX_TEXT) {
                    throw invalid("plan exceeds row or text limit");
                }
                String[] parts = line.split("\t", -1);
                if (parts.length != 6) throw invalid("expected six tab-separated columns");
                int cx = integer(parts[0]);
                int cz = integer(parts[1]);
                int sy = integer(parts[2]);
                if (cx < -CHUNK_LIMIT || cx >= CHUNK_LIMIT || cz < -CHUNK_LIMIT || cz >= CHUNK_LIMIT
                        || sy < minSection || sy > maxSection) throw invalid("invalid chunk or section coordinates");
                if (current == null || cx != current.cx() || cz != current.cz()) {
                    long chunk = ((long) cx << 32) | Integer.toUnsignedLong(cz);
                    if (!seenChunks.add(chunk)) throw invalid("rows for a chunk must be adjacent");
                    if (seenChunks.size() > MAX_GROUPS) throw invalid("too many chunks in plan");
                    current = new Group<>(cx, cz, new ArrayList<>());
                    groups.add(current);
                    occupied.clear();
                }
                if (!parts[3].startsWith("minecraft:")) throw invalid("source must be in the minecraft namespace");
                if (!(parts[4].startsWith("arcana:hub_block/") || parts[4].startsWith("arcana:decor/"))) {
                    throw invalid("target must use arcana:hub_block/ or arcana:decor/");
                }
                S source = state(states, parts[3], stateResolver);
                S target = state(states, parts[4], stateResolver);
                BitSet section = occupied.computeIfAbsent(sy, ignored -> new BitSet(SECTION_SIZE));
                String[] partsOfRuns = parts[5].split(",", -1);
                if (partsOfRuns.length > SECTION_SIZE || (totalRuns += partsOfRuns.length) > MAX_RUNS) {
                    throw invalid("too many runs");
                }
                int[] runs = new int[partsOfRuns.length];
                for (int r = 0; r < partsOfRuns.length; r++) {
                    String run = partsOfRuns[r];
                    int colon = run.indexOf(':');
                    if (colon <= 0) throw invalid("expected start:length run");
                    int start = integer(run.substring(0, colon));
                    int length = integer(run.substring(colon + 1));
                    if (start < 0 || start >= SECTION_SIZE || length <= 0 || length > SECTION_SIZE - start) {
                        throw invalid("run goes outside section");
                    }
                    int end = start + length;
                    int occupiedAt = section.nextSetBit(start);
                    if (occupiedAt >= 0 && occupiedAt < end) throw invalid("overlapping section coordinates");
                    section.set(start, end);
                    if ((count += length) > expected) throw invalid("plan contains more than expected=" + expected);
                    runs[r] = (start << 13) | end;
                }
                current.rows().add(new Row<>(sy, source, target, runs));
            } catch (IllegalArgumentException e) {
                throw invalid("TSV line " + lineNumber + ": " + e.getMessage(), e);
            }
        }
        if (count != expected) throw invalid("plan contains " + count + " positions, expected=" + expected);
        return groups;
    }

    private static <S> S state(Map<String, S> states, String key, StateResolver<S> resolver) {
        S cached = states.get(key);
        if (cached != null) return cached;
        if (states.size() >= MAX_STATES || key.length() > 1024) throw invalid("state exceeds plan limits");
        try {
            S resolved = resolver.resolve(key);
            if (resolved == null) throw invalid("unresolved state");
            states.put(key, resolved);
            return resolved;
        } catch (Exception e) {
            throw invalid("invalid exact state " + key + ": " + e.getMessage(), e);
        }
    }

    private static String line(BufferedReader reader) throws IOException {
        var result = new StringBuilder();
        for (int c; (c = reader.read()) != -1;) {
            if (c == '\n') return finishLine(result);
            if (result.length() == MAX_LINE) throw invalid("line exceeds length limit");
            result.append((char) c);
        }
        return result.isEmpty() ? null : finishLine(result);
    }

    private static String finishLine(StringBuilder line) {
        if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') line.setLength(line.length() - 1);
        return line.toString();
    }

    private static int integer(String text) {
        if (text.isEmpty() || text.length() > 11) throw invalid("invalid integer");
        for (int i = text.charAt(0) == '-' ? 1 : 0; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') throw invalid("invalid integer");
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw invalid("invalid integer", e);
        }
    }

    static int start(int run) { return run >>> 13; }
    static int end(int run) { return run & 8191; }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
    private static IllegalArgumentException invalid(String message, Throwable cause) { return new IllegalArgumentException(message, cause); }

    private HubBlockPlan() {}
}
