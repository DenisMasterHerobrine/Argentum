package dev.denismasterherobrine.argentum.launch.discovery;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.gate.MixinContainers;
import dev.denismasterherobrine.argentum.launch.scan.PreparedToml;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.ModDirTransformerDiscoverer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyJars {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final String SUFFIX = ".jar";
    private static final String MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final String PLACEHOLDER = "connector:placeholder";

    private static final Map<Path, CompletableFuture<LockFreeJarContents.Opened>> OPENED = new ConcurrentHashMap<>();
    private static final Set<Path> PLAIN_NEOFORGE_MODS = ConcurrentHashMap.newKeySet();
    private static volatile ExecutorService pool;

    private EarlyJars() {}

    static List<Path> jarsIn(Path folder) throws IOException {
        try (var listing = Files.list(folder)) {
            return listing.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(SUFFIX))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        }
    }

    public static Executor pool() {
        ExecutorService p = pool;
        if (p == null) {
            synchronized (EarlyJars.class) {
                p = pool;
                if (p == null) {
                    int threads = threads();
                    AtomicInteger counter = new AtomicInteger();
                    var executor = new java.util.concurrent.ThreadPoolExecutor(threads, threads, 5, java.util.concurrent.TimeUnit.SECONDS,
                            new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                                Thread t = new Thread(r, "argentum-jar-open-" + counter.incrementAndGet());
                                t.setDaemon(true);
                                return t;
                            });
                    executor.allowCoreThreadTimeOut(true);
                    p = executor;
                    pool = p;
                }
            }
        }
        return p;
    }

    static int threads() {
        return Math.max(2, dev.denismasterherobrine.argentum.launch.Threads.count("jars", 16));
    }

    public static void start() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("parallel_mod_discovery") || !LockFreeJarContents.available()) {
            return;
        }
        try {
            Set<Path> excluded = new HashSet<>(ModDirTransformerDiscoverer.allExcluded());
            for (Path file : jarsIn(FMLPaths.MODSDIR.get())) {
                if (!excluded.contains(file) && Files.isRegularFile(file)) {
                    open(file);
                }
            }
        } catch (Throwable t) {
            LOG.debug("The mods folder's jars are opened when FML asks for them", t);
        }
    }

    static CompletableFuture<LockFreeJarContents.Opened> open(Path file) {
        CompletableFuture<LockFreeJarContents.Opened> future = new CompletableFuture<>();
        CompletableFuture<LockFreeJarContents.Opened> known = OPENED.putIfAbsent(file, future);
        if (known != null) {
            return known;
        }
        String key;
        try {
            key = LockFreeJarContents.reserveKey(file);
        } catch (Throwable t) {
            future.complete(null);
            return null;
        }
        pool().execute(() -> {
            LockFreeJarContents.Opened opened = null;
            try {
                opened = LockFreeJarContents.open(file, key);
                if (isPlainNeoForgeMod(opened.unionFileSystem())) {
                    PLAIN_NEOFORGE_MODS.add(file);
                }
            } catch (Throwable t) {
                // FML opens it again and reports the problem
            }
            future.complete(opened);
            if (opened != null) {
                NestedJarOpener.openAll(opened.unionFileSystem());
                dev.denismasterherobrine.argentum.launch.scan.CoremodEngineWarmUp.prepare(opened.unionFileSystem());
                PreparedToml.prepare(opened.unionFileSystem());
                MixinContainers.prepare(file);
            }
        });
        return future;
    }

    private static boolean isPlainNeoForgeMod(FileSystem jar) {
        try {
            Path toml = jar.getPath(MODS_TOML);
            return Files.exists(toml) && !new String(Files.readAllBytes(toml), StandardCharsets.UTF_8).contains(PLACEHOLDER);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static boolean isPlainNeoForgeMod(Path file) {
        return PLAIN_NEOFORGE_MODS.contains(file);
    }

    static void taken(Path file) {
        OPENED.remove(file);
    }

    static void closeRest() {
        for (Path file : List.copyOf(OPENED.keySet())) {
            CompletableFuture<LockFreeJarContents.Opened> future = OPENED.remove(file);
            if (future != null) {
                future.thenAccept(opened -> {
                    if (opened != null) {
                        NestedJarOpener.discard(opened.unionFileSystem());
                        LockFreeJarContents.closeUnregistered(opened.unionFileSystem());
                    }
                });
            }
        }
    }
}
