package dev.mcharry.arcana.preview.capture;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** Test client only. RenderTarget readback never touches the desktop or the native window pixels. */
public final class PreviewCapture {
    private static final String OUTPUT_PROPERTY = "arcana.preview.output";
    private static final long FRAME_INTERVAL_NANOS = 1_000_000_000L / 24;
    private static final int MAX_PENDING = 3;
    private static final Pattern SECTION_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern WINDOWS_DEVICE_NAME = Pattern.compile("con|prn|aux|nul|(?:com|lpt)[0-9]");
    private static final Object LOCK = new Object();
    private static final Map<String, Section> SECTIONS = new LinkedHashMap<>();
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Arcana preview frame writer");
        thread.setDaemon(true);
        return thread;
    });

    private static Path framesRoot;
    private static Section active;
    private static Section alternate;
    private static boolean sideCamera;
    private static boolean deadlineSet;
    private static long nextFrameNanos;
    private static int pending;
    private static boolean finishing;
    private static boolean finished;
    private static Throwable failure;

    private PreviewCapture() {}

    /** Select a section or pause new requests with null. Pending frames retain their original section. */
    public static void section(String name) {
        select(name, null);
    }

    /** Alternate shots in one live session; only switch after a frame has been accepted. */
    public static void pairedSection(String name) {
        select(name == null ? null : name + "-first-person", name == null ? null : name + "-third-person");
        Minecraft.getInstance().options.setCameraType(CameraType.FIRST_PERSON);
    }

    private static void select(String name, String second) {
        synchronized (LOCK) {
            if (finishing) {
                if (name == null) return;
                throw new IllegalStateException("Arcana preview capture has already been finished");
            }
            Section selected = getSection(name);
            if (active != selected || alternate != null || second != null) {
                active = selected;
                alternate = getSection(second);
                sideCamera = false;
                deadlineSet = false;
            }
        }
    }

    private static Section getSection(String name) {
        if (name == null) return null;
        String key = name.toLowerCase(Locale.ROOT);
        if (!SECTION_NAME.matcher(name).matches() || WINDOWS_DEVICE_NAME.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid Arcana preview section: " + name);
        }
        var section = SECTIONS.computeIfAbsent(key, ignored -> new Section(name));
        if (!section.name.equals(name)) {
            throw new IllegalArgumentException("Arcana preview section has conflicting spelling: " + name);
        }
        return section;
    }

    /** Stop scheduling new readbacks, then drain images and finalize timestamps without blocking the render thread. */
    public static void finish() {
        synchronized (LOCK) {
            if (!finishing) {
                active = null;
                finishing = true;
                finishIfDrained();
            }
        }
    }

    /** True after finish and final file closure. Throws if capture or output failed. */
    public static boolean flushed() {
        synchronized (LOCK) {
            if (finished && failure != null) {
                throw new IllegalStateException("Arcana preview capture did not flush successfully", failure);
            }
            return finished;
        }
    }

    /** Called on the render thread after GameRenderer.render(), once the HUD is composited. */
    public static void afterGameRender(RenderTarget target) {
        Frame frame;
        synchronized (LOCK) {
            if (active == null || failure != null || pending >= MAX_PENDING || target.getColorTexture() == null) return;
            long now = System.nanoTime();
            if (deadlineSet && now - nextFrameNanos < 0) return;
            if (!deadlineSet || now - nextFrameNanos >= FRAME_INTERVAL_NANOS) nextFrameNanos = now;
            nextFrameNanos += FRAME_INTERVAL_NANOS;
            deadlineSet = true;
            if (active.requested == 0) active.firstFrameNanos = now;
            frame = new Frame(active, ++active.requested, now - active.firstFrameNanos);
            pending++;
            if (alternate != null) {
                Section next = alternate;
                alternate = active;
                active = next;
                sideCamera = !sideCamera;
                Minecraft.getInstance().options.setCameraType(sideCamera ? CameraType.THIRD_PERSON_BACK : CameraType.FIRST_PERSON);
            }
        }

        try {
            // The game enqueues a GPU readback and passes ownership of the NativeImage to this callback.
            Screenshot.takeScreenshot(target, image -> WRITER.execute(() -> writeFrame(frame, image)));
        } catch (RuntimeException error) {
            completeFrame(error);
        }
    }

    private static void writeFrame(Frame frame, NativeImage image) {
        Throwable error = null;
        try (image) {
            Section section = frame.section();
            if (section.directory == null) {
                section.directory = Files.createDirectory(framesRoot().resolve(section.name));
            }
            image.writeToFile(section.directory.resolve(frame.filename()));
            section.written.put(frame.index(), frame);
        } catch (IOException | RuntimeException failure) {
            error = failure;
        } finally {
            completeFrame(error);
        }
    }

    // WRITER only. A pre-created run directory is fine, but it must not already have a frames directory.
    private static Path framesRoot() throws IOException {
        if (framesRoot == null) {
            String output = System.getProperty(OUTPUT_PROPERTY);
            if (output == null || output.isBlank()) throw new IOException("Missing -D" + OUTPUT_PROPERTY);
            Path root = Path.of(output).toAbsolutePath().normalize();
            Files.createDirectories(root);
            framesRoot = Files.createDirectory(root.resolve("frames"));
        }
        return framesRoot;
    }

    private static void completeFrame(Throwable error) {
        synchronized (LOCK) {
            if (error != null && failure == null) failure = error;
            pending--;
            finishIfDrained();
        }
    }

    // LOCK held; once finishing, this is reachable with pending == 0 exactly once.
    private static void finishIfDrained() {
        if (!finishing || pending != 0) return;
        WRITER.execute(PreviewCapture::writeTimestamps);
        WRITER.shutdown();
    }

    private static void writeTimestamps() {
        try {
            for (Section section : SECTIONS.values()) {
                if (section.written.isEmpty()) continue;
                try (BufferedWriter tsv = Files.newBufferedWriter(section.directory.resolve("timestamps.tsv"),
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    tsv.write("filename\tseconds\n");
                    for (Frame frame : section.written.values()) {
                        tsv.write(String.format(Locale.ROOT, "%s\t%.9f\n", frame.filename(),
                                frame.elapsedNanos() / 1_000_000_000.0));
                    }
                }
            }
        } catch (IOException | RuntimeException error) {
            synchronized (LOCK) {
                if (failure == null) failure = error;
            }
        } finally {
            synchronized (LOCK) {
                finished = true;
            }
        }
    }

    private static final class Section {
        private final String name;
        private int requested;
        private long firstFrameNanos;
        private Path directory;
        private final Map<Integer, Frame> written = new TreeMap<>();

        private Section(String name) {
            this.name = name;
        }
    }

    private record Frame(Section section, int index, long elapsedNanos) {
        private String filename() {
            return String.format(Locale.ROOT, "frame-%06d.png", index);
        }
    }
}
