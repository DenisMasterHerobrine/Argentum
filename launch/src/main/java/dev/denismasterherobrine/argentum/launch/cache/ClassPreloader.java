package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import org.objectweb.asm.ClassReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;

// Preload threads must never enter Mixin: they would hold a class loading lock while waiting for its lock (deadlock).
public final class ClassPreloader {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/preload");
    private static final ConcurrentLinkedQueue<String> LOADED = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger RECORDED = new AtomicInteger();
    private static final int MAX_RECORDED = 400_000;
    private static final int MAX_DEPTH = 64;
    private static volatile boolean recording;
    private static volatile boolean running;

    static final class Declined extends RuntimeException {
        static final Declined INSTANCE = new Declined();

        private Declined() {
            super("left to the thread that needs the class", null, false, false);
        }
    }

    private static final class Worker extends Thread {
        Worker(Runnable task, String name) {
            super(task, name);
        }
    }

    private ClassPreloader() {}

    static boolean enabled() {
        LaunchConfig config = LaunchConfig.get();
        return !config.disabled && config.feature("preload_classes");
    }

    static boolean onWorker() {
        return Thread.currentThread() instanceof Worker;
    }

    static void record(String name) {
        if (recording && RECORDED.incrementAndGet() < MAX_RECORDED) {
            LOADED.add(name);
        }
    }

    private static Path listFile() {
        return FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("classes").resolve("preload-" + String.valueOf(FMLLoader.getDist()).toLowerCase(Locale.ROOT) + ".txt");
    }

    static void start(ClassLoader gameLoader) {
        if (!enabled()) {
            return;
        }
        recording = true;
        StartupTimeline.onFinish(ClassPreloader::saveList);
        Thread thread = new Thread(() -> prepare(gameLoader), "argentum-class-preload");
        thread.setDaemon(true);
        thread.start();
    }

    private static void prepare(ClassLoader gameLoader) {
        List<String> names;
        try {
            Path file = listFile();
            names = Files.isRegularFile(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();
        } catch (IOException e) {
            names = List.of();
        }
        if (names.isEmpty()) {
            return;
        }
        Run run;
        try {
            run = new Run(gameLoader, names.toArray(new String[0]));
        } catch (Throwable t) {
            LOG.info("Class preloading off: loader or Mixin internals differ ({})", t.toString());
            return;
        }
        running = true;
        for (int t = 0; t < run.threads; t++) {
            Thread thread = new Worker(run::work, "argentum-class-preload-" + t);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            thread.setContextClassLoader(gameLoader);
            thread.start();
        }
    }

    private static final class Run {
        final ClassLoader loader;
        final String[] names;
        final MixinCacheSupport mixin;
        final MethodHandle findLoaded;
        final Map<?, ?> packageLoaders;
        final int threads = dev.denismasterherobrine.argentum.launch.Threads.count("preload", Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2 - 1)));
        final AtomicInteger next = new AtomicInteger();
        final Map<String, ConcurrentLinkedQueue<String>> waiting = new ConcurrentHashMap<>();
        final ConcurrentLinkedQueue<String> ready = new ConcurrentLinkedQueue<>();
        final AtomicBoolean checking = new AtomicBoolean();
        volatile long nextCheck;
        final AtomicInteger loadedLater = new AtomicInteger();
        final AtomicInteger loaded = new AtomicInteger();
        final AtomicInteger known = new AtomicInteger();
        final AtomicInteger declined = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        volatile int configs;
        long started;

        Run(ClassLoader loader, String[] names) throws Throwable {
            this.loader = loader;
            this.names = names;
            this.mixin = new MixinCacheSupport();
            this.findLoaded = MethodHandles.publicLookup().findVirtual(loader.getClass(), "getLoadedClass", MethodType.methodType(Class.class, String.class));
            Class<?> type = Class.forName("cpw.mods.cl.ModuleClassLoader", false, loader.getClass().getClassLoader());
            this.packageLoaders = (Map<?, ?>) Internals.lookup().findGetter(type, "parentLoaders", Map.class).invoke(loader);
        }

        void work() {
            while (!mixin.settled() || mixin.transformedCount() < 1) {
                if (!running) {
                    return;
                }
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
            synchronized (this) {
                if (started == 0) {
                    started = System.nanoTime();
                    configs = Mixins.getConfigs().size();
                    StartupTimeline.mark("preload.start (" + names.length + " classes listed, " + threads + " threads)");
                }
            }
            boolean listDone = false;
            while (running) {
                if (Mixins.getConfigs().size() != configs) {
                    LOG.info("A mixin config was registered late; class preloading stops");
                    running = false;
                    break;
                }
                checkWaiting();
                String name = ready.poll();
                boolean later = name != null;
                if (!later) {
                    int i = listDone ? names.length : next.getAndIncrement();
                    if (i < names.length) {
                        name = names[i];
                    } else {
                        if (!listDone) {
                            listDone = true;
                            if (finished.incrementAndGet() == threads) {
                                StartupTimeline.mark(String.format(Locale.ROOT, "preload.end (%d loaded ahead, %d already loaded, %d left to others, %d failed, %d ms)",
                                        loaded.get(), known.get(), declined.get(), failed.get(), (System.nanoTime() - started) / 1_000_000));
                            }
                        }
                        if (waiting.isEmpty()) {
                            break;
                        }
                        try {
                            Thread.sleep(2);
                        } catch (InterruptedException e) {
                            break;
                        }
                        continue;
                    }
                }
                if (isLoaded(name)) {
                    if (!later) {
                        known.incrementAndGet();
                    }
                    continue;
                }
                String above = load(name, name.replace('.', '/'), 0);
                if (above == null) {
                    if (later) {
                        loadedLater.incrementAndGet();
                    }
                } else if (above != FAILED && !above.equals(name)) {
                    ConcurrentLinkedQueue<String> queue = waiting.get(above);
                    if (queue != null) {
                        queue.add(name);
                    }
                }
            }
            if (quit.incrementAndGet() == threads) {
                StartupTimeline.mark(String.format(Locale.ROOT, "preload.over (%d more loaded once the class above them was; %d classes were left)",
                        loadedLater.get(), waiting.size()));
            }
        }

        final AtomicInteger quit = new AtomicInteger();

        private void checkWaiting() {
            long now = System.nanoTime();
            if (now < nextCheck || waiting.isEmpty() || !checking.compareAndSet(false, true)) {
                return;
            }
            try {
                for (Iterator<Map.Entry<String, ConcurrentLinkedQueue<String>>> it = waiting.entrySet().iterator(); it.hasNext(); ) {
                    Map.Entry<String, ConcurrentLinkedQueue<String>> e = it.next();
                    if (isLoaded(e.getKey())) {
                        it.remove();
                        String name;
                        while ((name = e.getValue().poll()) != null) {
                            ready.add(name);
                        }
                    }
                }
                nextCheck = System.nanoTime() + 1_000_000L;
            } finally {
                checking.set(false);
            }
        }

        private boolean isLoaded(String name) {
            try {
                return (Class<?>) findLoaded.invoke(loader, name) != null;
            } catch (Throwable t) {
                return false;
            }
        }

        private String load(String name, String internal, int depth) {
            if (waiting.containsKey(name)) {
                return name;
            }
            // Mixin and its libraries are loaded under Mixin's lock: never here.
            if (depth > MAX_DEPTH || name.startsWith("org.spongepowered.") || name.startsWith("com.llamalad7.mixinextras.") || name.contains(".mixinsquared.")) {
                declined.incrementAndGet();
                return FAILED;
            }
            String[] supers = ClassHierarchy.supertypes(internal);
            if (supers == null && (supers = readSupertypes(internal)) == null) {
                failed.incrementAndGet();
                return FAILED;
            }
            for (String s : supers) {
                String dotted = s.replace('/', '.');
                if (!ofLayerBelow(dotted) && !isLoaded(dotted)) {
                    String above = load(dotted, s, depth + 1);
                    if (above != null) {
                        return above;
                    }
                }
            }
            try {
                Class.forName(name, false, loader);
                loaded.incrementAndGet();
                return null;
            } catch (Declined e) {
                declined.incrementAndGet();
                waiting.putIfAbsent(name, new ConcurrentLinkedQueue<>());
                return name;
            } catch (Throwable t) {
                failed.incrementAndGet();
                return FAILED;
            }
        }

        private static final String FAILED = "";

        private boolean ofLayerBelow(String name) {
            if (name.startsWith("java.")) {
                return true;
            }
            int dot = name.lastIndexOf('.');
            Object owner = dot < 0 ? null : packageLoaders.get(name.substring(0, dot));
            return owner != null && owner != loader;
        }

        private String[] readSupertypes(String internal) {
            try (InputStream in = loader.getResourceAsStream(internal + ".class")) {
                if (in == null) {
                    return null;
                }
                ClassReader reader = new ClassReader(in.readAllBytes());
                String[] interfaces = reader.getInterfaces();
                String superName = reader.getSuperName();
                if (superName == null) {
                    return interfaces;
                }
                String[] out = Arrays.copyOf(interfaces, interfaces.length + 1);
                out[interfaces.length] = superName;
                return out;
            } catch (Throwable t) {
                return null;
            }
        }
    }

    private static void saveList() {
        running = false;
        recording = false;
        List<String> names = new ArrayList<>(new java.util.LinkedHashSet<>(LOADED));
        LOADED.clear();
        if (names.isEmpty()) {
            return;
        }
        try {
            Path file = listFile();
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, names, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.debug("Could not save the class preload list", e);
        }
    }
}
