package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class EarlyOpener {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final Map<Path, CompletableFuture<JarFileContents>> OPENED = new ConcurrentHashMap<>();
    static final int THREADS = Math.max(2, Math.min(12, Runtime.getRuntime().availableProcessors()));
    private static volatile ExecutorService pool;
    private static volatile boolean over;

    private EarlyOpener() {}

    static synchronized ExecutorService pool() {
        if (pool == null) {
            AtomicInteger counter = new AtomicInteger();
            ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "argentum-discovery-" + counter.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            executor.allowCoreThreadTimeOut(true);
            pool = executor;
        }
        return pool;
    }

    static void start() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("parallel_mod_discovery")) {
            return;
        }
        try {
            for (Path file : jarsIn(FMLPaths.MODSDIR.get())) {
                open(file);
            }
        } catch (IOException e) {
            LOG.debug("Could not list the mods folder early", e);
        }
    }

    // Same order as FML's mods folder locator.
    static List<Path> jarsIn(Path folder) throws IOException {
        try (var files = Files.list(folder)) {
            return files.filter(p -> lower(p).endsWith(".jar")).sorted(Comparator.comparing(EarlyOpener::lower)).toList();
        }
    }

    private static String lower(Path p) {
        return p.getFileName().toString().toLowerCase(Locale.ROOT);
    }

    // Null for a jar that cannot be opened: FML opens it itself and reports why.
    static CompletableFuture<JarFileContents> open(Path file) {
        if (over) {
            return CompletableFuture.completedFuture(null);
        }
        return OPENED.computeIfAbsent(file, f -> CompletableFuture.supplyAsync(() -> {
            try {
                return Files.isRegularFile(f) ? new JarFileContents(f) : null;
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }, pool()));
    }

    static void closeRest() {
        over = true;
        for (Path file : List.copyOf(OPENED.keySet())) {
            CompletableFuture<JarFileContents> opened = OPENED.remove(file);
            if (opened != null) {
                opened.thenAccept(jar -> {
                    if (jar != null) {
                        jar.close();
                    }
                });
            }
        }
    }

    static void taken(Path file) {
        OPENED.remove(file);
    }
}
