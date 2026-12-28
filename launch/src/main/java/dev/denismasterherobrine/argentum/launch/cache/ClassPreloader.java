package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.objectweb.asm.ClassReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;

// A thread that loads a class holds the lock of that class. Here none may enter Mixin then, or wait for its lock: whoever is inside Mixin may need the class.
public final class ClassPreloader {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/preload");
    private static final ConcurrentLinkedQueue<String> LOADED = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger RECORDED = new AtomicInteger();
    private static final int MAX_RECORDED = 400_000;
    private static final int MAX_DEPTH = 64;
    // The classes that are left wait for others to load. Not every game tells when it has started.
    private static final long MAX_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
    private static volatile boolean recording;
    private static volatile boolean running;

    public static final class Declined extends RuntimeException {
        static final Declined INSTANCE = new Declined();

        private Declined() {
            super("left to the thread that needs the class", null, false, false);
        }
    }

    private record Made(byte[] input, byte[] out) {}

    private static final class Worker extends Thread {
        // For the class this thread is loading: what was made of it, and of classes read for it, while it was not being loaded.
        private final Map<String, Made> made = new HashMap<>();
        private String key;
        private byte[] input;
        private Supplier<byte[]> maker;
        // Making something of a class now, with none being loaded.
        private boolean making;

        Worker(Runnable task, String name) {
            super(task, name);
        }

        // False if there is nothing to make, or it cannot be made ahead.
        private boolean make() {
            Supplier<byte[]> wanted = maker;
            maker = null;
            if (wanted == null || made.containsKey(key)) {
                return false;
            }
            making = true;
            try {
                byte[] out = wanted.get();
                if (out == null) {
                    return false;
                }
                made.put(key, new Made(input, out));
                return true;
            } catch (Declined e) {
                return false;
            } finally {
                making = false;
            }
        }

        private void forget() {
            made.clear();
            maker = null;
            input = null;
        }
    }

    private ClassPreloader() {}

    public static boolean enabled() {
        LaunchConfig config = LaunchConfig.get();
        return !config.disabled && config.feature("preload_classes");
    }

    // Whether this thread is loading a class ahead. It holds the lock of that class then, and must neither enter Mixin nor wait for its lock.
    // Not while it makes something of a class: code that needs another class then has to get it. One that is refused is missing in that code for good.
    public static boolean loading() {
        return Thread.currentThread() instanceof Worker worker && !worker.making;
    }

    // Gives a class back that a preloading thread must not load; does nothing on other threads.
    public static void decline() {
        if (loading()) {
            throw Declined.INSTANCE;
        }
    }

    // What the maker makes of a class, for a thread that is loading: made while it holds no lock. The first call ends the loading, which then starts again.
    static byte[] madeOutside(String key, byte[] input, Supplier<byte[]> maker) {
        Worker worker = (Worker) Thread.currentThread();
        Made made = worker.made.get(key);
        if (made != null && Arrays.equals(made.input(), input)) {
            return made.out();
        }
        worker.key = key;
        worker.input = input;
        worker.maker = maker;
        throw Declined.INSTANCE;
    }

    public static void record(String name) {
        if (recording && RECORDED.incrementAndGet() < MAX_RECORDED) {
            LOADED.add(name);
        }
    }

    private static Path listFile() {
        return LoaderBackend.get().gameDir().resolve(".argentum").resolve("classes").resolve(LoaderBackend.get().dedicatedServer() ? "preload-dedicated_server.txt" : "preload-client.txt");
    }

    public static void start(ClassLoader gameLoader) {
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
        final Predicate<String> belowGame;
        final int threads = dev.denismasterherobrine.argentum.launch.Threads.count("preload", Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2 - 1)));
        final AtomicInteger next = new AtomicInteger();
        final Map<String, ConcurrentLinkedQueue<String>> waiting = new ConcurrentHashMap<>();
        final ConcurrentLinkedQueue<String> ready = new ConcurrentLinkedQueue<>();
        final AtomicBoolean checking = new AtomicBoolean();
        final java.util.Set<String> below = ConcurrentHashMap.newKeySet();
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
            this.findLoaded = Internals.lookup().findVirtual(ClassLoader.class, "findLoadedClass", MethodType.methodType(Class.class, String.class));
            this.belowGame = LoaderBackend.get().belowGame(loader);
        }

        void work() {
            long since = System.nanoTime();
            while (!mixin.settled() || mixin.transformedCount() < 1) {
                if (!running || System.nanoTime() - since > MAX_NANOS) {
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
                        if (waiting.isEmpty() || System.nanoTime() - started > MAX_NANOS) {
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
                if (ofLayerBelow(dotted)) {
                    if (!presentBelow(dotted)) {
                        declined.incrementAndGet();
                        return FAILED;
                    }
                } else if (!isLoaded(dotted)) {
                    String above = load(dotted, s, depth + 1);
                    if (above != null) {
                        return above;
                    }
                }
            }
            Throwable problem = define(name);
            if (problem == null) {
                loaded.incrementAndGet();
                return null;
            }
            if (isDeclined(problem)) {
                declined.incrementAndGet();
                LoaderBackend.get().leftToOthers(name);
                waiting.putIfAbsent(name, new ConcurrentLinkedQueue<>());
                return name;
            }
            failed.incrementAndGet();
            return FAILED;
        }

        // Null if the class is loaded.
        private Throwable define(String name) {
            Worker worker = (Worker) Thread.currentThread();
            try {
                while (true) {
                    worker.maker = null;
                    try {
                        Class.forName(name, false, loader);
                        return null;
                    } catch (Throwable t) {
                        if (!isDeclined(t) || !worker.make()) {
                            return t;
                        }
                    }
                }
            } finally {
                worker.forget();
            }
        }

        private static final String FAILED = "";

        // Fabric's class loader wraps what its transformers throw.
        private static boolean isDeclined(Throwable t) {
            for (int i = 0; t != null && i < 8; i++, t = t.getCause()) {
                if (t instanceof Declined) {
                    return true;
                }
            }
            return false;
        }

        private boolean ofLayerBelow(String name) {
            return name.startsWith("java.") || belowGame.test(name);
        }

        // Some mods define classes in packages of libraries while the game starts (FerriteCore in Guava's): what extends one has to wait for it.
        private boolean presentBelow(String name) {
            if (name.startsWith("java.") || below.contains(name)) {
                return true;
            }
            // Not only missing: Fabric's loader makes such a class itself and may leave it to the thread that needs it (Declined).
            if (define(name) != null) {
                return false;
            }
            below.add(name);
            return true;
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
