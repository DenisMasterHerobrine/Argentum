package dev.denismasterherobrine.argentum.launch.diag;

import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StartupTimeline {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/timeline");

    public record Mark(String name, double millisSinceJvmStart, String thread) {}

    private static final long JVM_START_MS = ManagementFactory.getRuntimeMXBean().getStartTime();
    private static final long ORIGIN_MS = System.currentTimeMillis();
    private static final long ORIGIN_NANOS = System.nanoTime();
    private static final List<Mark> MARKS = new ArrayList<>();
    private static volatile boolean reported;

    public static final AtomicLong CLASSES_SEEN = new AtomicLong();
    public static final AtomicLong DIST_SKIPPED = new AtomicLong();
    public static final AtomicLong DIST_DELEGATED = new AtomicLong();
    public static final AtomicLong DIST_REWRITES = new AtomicLong();
    public static final AtomicLong DIST_NANOS = new AtomicLong();
    public static final AtomicLong MIXIN_SKIPPED = new AtomicLong();
    public static final AtomicLong MIXIN_DELEGATED = new AtomicLong();
    public static final AtomicLong MIXIN_REWRITES = new AtomicLong();
    public static final AtomicLong MIXIN_NANOS = new AtomicLong();
    public static final AtomicLong VERIFY_MISMATCHES = new AtomicLong();
    public static final AtomicLong SCAN_CACHE_HITS = new AtomicLong();
    public static final AtomicLong SCAN_CACHE_MISSES = new AtomicLong();
    public static final AtomicLong SCAN_FAST_CLASSES = new AtomicLong();
    public static final AtomicLong ZIP_TUNED = new AtomicLong();
    public static final AtomicLong ZIP_MAPPED = new AtomicLong();
    public static final AtomicLong LIBJF_SUPERTYPES = new AtomicLong();

    private StartupTimeline() {}

    public static double now() {
        return (ORIGIN_MS - JVM_START_MS) + (System.nanoTime() - ORIGIN_NANOS) / 1_000_000.0;
    }

    public static void mark(String name) {
        Mark mark = new Mark(name, now(), Thread.currentThread().getName());
        synchronized (MARKS) {
            MARKS.add(mark);
        }
        LOG.debug("[{} ms] {}", String.format(Locale.ROOT, "%.0f", mark.millisSinceJvmStart), name);
    }

    public static boolean isReported() {
        return reported;
    }

    public static List<Mark> marks() {
        synchronized (MARKS) {
            return List.copyOf(MARKS);
        }
    }

    public static String report() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("Argentum startup timeline (ms since JVM start)\n");
        double previous = 0;
        for (Mark m : marks()) {
            sb.append(String.format(Locale.ROOT, "  %9.0f  (+%7.0f)  %-45s [%s]%n", m.millisSinceJvmStart, m.millisSinceJvmStart - previous, m.name, m.thread));
            previous = m.millisSinceJvmStart;
        }
        // Not counted by the newer loader (FML 10 and later), which has neither launch plugins nor zip file systems.
        boolean modLauncher = CLASSES_SEEN.get() > 0;
        if (modLauncher) {
            sb.append("Class pipeline\n");
            row(sb, "classes offered to launch plugins", CLASSES_SEEN.get());
            row(sb, "dist cleaner: skipped (no @OnlyIn)", DIST_SKIPPED.get());
            row(sb, "dist cleaner: delegated", DIST_DELEGATED.get());
            row(sb, "dist cleaner: actual rewrites", DIST_REWRITES.get());
            row(sb, "dist cleaner: time in plugin (ms)", DIST_NANOS.get() / 1_000_000L);
            row(sb, "mixin: skipped (no targeting mixin)", MIXIN_SKIPPED.get());
            row(sb, "mixin: delegated", MIXIN_DELEGATED.get());
            row(sb, "mixin: actual rewrites", MIXIN_REWRITES.get());
            row(sb, "mixin: time in plugin (ms)", MIXIN_NANOS.get() / 1_000_000L);
            row(sb, "LibJF supertype reads answered from index", LIBJF_SUPERTYPES.get());
        }
        sb.append("Scan\n");
        row(sb, "scan cache hits (jars)", SCAN_CACHE_HITS.get());
        row(sb, "scan cache misses (jars)", SCAN_CACHE_MISSES.get());
        if (modLauncher) {
            row(sb, "classes scanned by fast scanner", SCAN_FAST_CLASSES.get());
            row(sb, "zip file systems tuned", ZIP_TUNED.get());
            row(sb, "zip file systems memory-mapped", ZIP_MAPPED.get());
        }
        row(sb, "verify-mode mismatches", VERIFY_MISMATCHES.get());
        for (java.util.function.Supplier<String> section : SECTIONS) {
            try {
                String text = section.get();
                if (text != null && !text.isEmpty()) {
                    sb.append(text);
                    if (!text.endsWith("\n")) {
                        sb.append('\n');
                    }
                }
            } catch (RuntimeException e) {
                LOG.debug("Timeline section failed", e);
            }
        }
        return sb.toString();
    }

    private static final List<java.util.function.Supplier<String>> SECTIONS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<Runnable> ON_FINISH = new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addSection(java.util.function.Supplier<String> section) {
        SECTIONS.add(section);
    }

    private static volatile Thread afterStartup;

    public static void onFinish(Runnable action) {
        ON_FINISH.add(action);
    }

    public static void row(StringBuilder sb, String label, String value) {
        sb.append(String.format(Locale.ROOT, "  %-40s %12s%n", label, value));
    }

    public static void row(StringBuilder sb, String label, long value) {
        sb.append(String.format(Locale.ROOT, "  %-40s %12d%n", label, value));
    }

    public static synchronized void finish(String finalMark) {
        if (reported) {
            return;
        }
        mark(finalMark);
        reported = true;
        String report = report();
        LOG.info("\n{}", report);
        try {
            Path gameDir = LoaderBackend.get().gameDir();
            if (gameDir != null) {
                Path logs = gameDir.resolve("logs");
                Files.createDirectories(logs);
                Files.writeString(logs.resolve("argentum-startup.txt"), report, StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not write argentum-startup.txt", e);
        }
        if (!ON_FINISH.isEmpty()) {
            Thread after = new Thread(() -> {
                for (Runnable action : ON_FINISH) {
                    try {
                        action.run();
                    } catch (Throwable t) {
                        LOG.warn("After-startup task failed", t);
                    }
                }
            }, "argentum-after-startup");
            after.setDaemon(true);
            after.start();
            afterStartup = after;
        }
    }

    public static void installShutdownHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (!reported) {
                finish("jvm.shutdown (title screen never reached)");
            }
            // Who quits right after the start would lose what is being kept for the next one.
            Thread after = afterStartup;
            if (after != null) {
                try {
                    after.join(5_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "argentum-timeline-shutdown"));
    }
}
