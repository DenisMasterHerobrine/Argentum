package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment.Option;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.transformers.MixinClassReader;

public final class MixinPrefetch {
    // The bytes of a class as they are before Mixin sees them.
    public interface ClassSource {
        byte[] buildTransformedClassNodeFor(String className) throws ClassNotFoundException;
    }

    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String MIXIN_DESC = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final long BUDGET_BYTES = 16L << 20;
    // How Mixin reads a class when it does not say; before it could say, always with expanded frames.
    public static final boolean SAYS_HOW = saysHow();
    private static final int PLAIN = SAYS_HOW ? 0 : org.objectweb.asm.ClassReader.EXPAND_FRAMES;
    private static final int NEW = 0, RUNNING = 1, DONE = 2, CLAIMED = 3;

    private static final class Entry {
        final String name;
        final int flags;
        final boolean mixin;
        final AtomicInteger state = new AtomicInteger(NEW);
        volatile byte[] bytes;
        volatile ClassNode node;

        Entry(String name, int flags, boolean mixin) {
            this.name = name;
            this.flags = flags;
            this.mixin = mixin;
        }
    }

    private final ClassSource loader;
    private final boolean verify;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final ExecutorService pool;
    private final Object budgetLock = new Object();
    private long buffered;
    private volatile boolean closed;
    private volatile boolean makeInfos;

    private final AtomicInteger served = new AtomicInteger();
    private final AtomicInteger inline = new AtomicInteger();
    private final AtomicInteger busy = new AtomicInteger();
    private final AtomicInteger notQueued = new AtomicInteger();
    private final AtomicInteger fetched = new AtomicInteger();
    private final AtomicInteger failed = new AtomicInteger();
    private final AtomicLong workerNanos = new AtomicLong();
    private final long startNanos = System.nanoTime();

    private MixinPrefetch(ClassSource loader, boolean verify, int threads) {
        this.loader = loader;
        this.verify = verify;
        ClassLoader gameLoader = Thread.currentThread().getContextClassLoader();
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Worker(r, dev.denismasterherobrine.argentum.launch.patch.MixinMetadataPatch.WORKER_NAME + n.getAndIncrement());
            t.setDaemon(true);
            t.setContextClassLoader(gameLoader);
            return t;
        });
    }

    private static final class Worker extends Thread {
        Worker(Runnable task, String name) {
            super(task, name);
        }
    }

    public static boolean onWorker() {
        return Thread.currentThread() instanceof Worker;
    }

    public static MixinPrefetch start(ClassSource loader, boolean verify) {
        try {
            List<Mixin> mixins = registeredMixins();
            if (mixins.isEmpty()) {
                return null;
            }
            int threads = dev.denismasterherobrine.argentum.launch.Threads.count("mixin", Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
            MixinPrefetch prefetch = new MixinPrefetch(loader, verify, threads);
            prefetch.makeInfos = MixinAhead.prepareClassInfos(dev.denismasterherobrine.argentum.launch.LaunchConfig.get());
            for (Mixin m : mixins) {
                prefetch.submit(m.name(), m.flags(), true);
            }
            StartupTimeline.mark("mixin.prefetch.start (" + mixins.size() + " mixin classes, " + threads + " threads)");
            return prefetch;
        } catch (Throwable t) {
            LOG.warn("Mixin class prefetch disabled: Mixin internals do not match expectations", t);
            return null;
        }
    }

    private record Mixin(String name, int flags) {}

    private static List<Mixin> registeredMixins() throws Throwable {
        var lookup = Internals.lookup();
        Class<?> configClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig", false, Config.class.getClassLoader());
        MethodHandle pkg = lookup.findGetter(configClass, "mixinPackage", String.class);
        MethodHandle common = lookup.findGetter(configClass, "mixinClasses", List.class);
        MethodHandle client = lookup.findGetter(configClass, "mixinClassesClient", List.class);
        MethodHandle server = lookup.findGetter(configClass, "mixinClassesServer", List.class);
        List<IMixinConfig> configs = new ArrayList<>();
        for (Config handle : Mixins.getConfigs()) {
            IMixinConfig config = handle.getConfig();
            if (configClass.isInstance(config)) {
                configs.add(config);
            }
        }
        configs.sort(Comparator.comparingInt(IMixinConfig::getPriority));
        List<Mixin> out = new ArrayList<>();
        for (IMixinConfig config : configs) {
            String prefix = (String) pkg.invoke(config);
            if (prefix == null || prefix.isEmpty()) {
                continue;
            }
            if (!prefix.endsWith(".")) {
                prefix += ".";
            }
            MixinEnvironment env = config.getEnvironment();
            int flags = env != null && expandsFrames(env) ? org.objectweb.asm.ClassReader.EXPAND_FRAMES : 0;
            MixinEnvironment.Side side = env != null ? env.getSide() : MixinEnvironment.Side.UNKNOWN;
            List<List<?>> lists = new ArrayList<>();
            lists.add((List<?>) common.invoke(config));
            lists.add((List<?>) (side == MixinEnvironment.Side.CLIENT ? client.invoke(config) : side == MixinEnvironment.Side.SERVER ? server.invoke(config) : null));
            for (List<?> list : lists) {
                if (list == null) {
                    continue;
                }
                for (Object name : list) {
                    if (name instanceof String s) {
                        out.add(new Mixin((prefix + s).replace('.', '/'), flags));
                    }
                }
            }
        }
        return out;
    }

    private static boolean expandsFrames(MixinEnvironment env) {
        try {
            return env.getOption(Option.CLASSREADER_EXPAND_FRAMES);
        } catch (NoSuchFieldError e) {
            return true; // Mixin 0.8.5 has no such option: it always does
        }
    }

    private void submit(String internalName, int flags, boolean mixin) {
        if (closed) {
            return;
        }
        Entry entry = new Entry(internalName, flags, mixin);
        if (entries.putIfAbsent(internalName, entry) == null) {
            try {
                pool.execute(() -> runOnWorker(entry));
            } catch (java.util.concurrent.RejectedExecutionException e) {
                entries.remove(internalName, entry);
            }
        }
    }

    private void runOnWorker(Entry entry) {
        if (closed || !entry.state.compareAndSet(NEW, RUNNING)) {
            return;
        }
        awaitBudget();
        long start = System.nanoTime();
        try {
            fetch(entry, true);
        } finally {
            entry.state.set(DONE);
            workerNanos.addAndGet(System.nanoTime() - start);
        }
        if (entry.mixin && entry.node != null) {
            for (String target : targets(entry.node)) {
                Entry t = new Entry(target, PLAIN, false);
                if (!closed && entries.putIfAbsent(target, t) == null) {
                    runOnWorker(t);
                }
            }
            for (String inner : innerClasses(entry.node)) {
                submit(inner, PLAIN, false);
            }
        }
    }

    private static final boolean DEDICATED_SERVER = isDedicatedServer();

    private static boolean isDedicatedServer() {
        return LoaderBackend.get().dedicatedServer();
    }

    private static boolean refusedByDistCleaner(String internalName) {
        if (!DEDICATED_SERVER) {
            return false;
        }
        if (internalName.startsWith("net/minecraft/client/") || internalName.startsWith("com/mojang/blaze3d/")) {
            return true;
        }
        return Boolean.TRUE.equals(dev.denismasterherobrine.argentum.launch.index.ClassIndex.needsDistCleaning(internalName));
    }

    private void fetch(Entry entry, boolean buffer) {
        if (buffer && refusedByDistCleaner(entry.name)) {
            failed.incrementAndGet();
            return;
        }
        byte[] bytes;
        try {
            bytes = loader.buildTransformedClassNodeFor(entry.name.replace('/', '.'));
        } catch (Throwable t) {
            failed.incrementAndGet();
            return;
        }
        if (bytes == null || bytes.length == 0) {
            failed.incrementAndGet();
            return;
        }
        boolean info = buffer && makeInfos && !entry.mixin && !entry.name.startsWith("java/");
        ClassNode node = info ? new MixinAhead.NodeWithInfo() : new ClassNode();
        try {
            new MixinClassReader(bytes, entry.name.replace('/', '.')).accept(node, entry.flags);
        } catch (Throwable t) {
            failed.incrementAndGet();
            return;
        }
        if (info) {
            MixinAhead.makeInfo((MixinAhead.NodeWithInfo) node);
        }
        entry.bytes = bytes;
        entry.node = node;
        fetched.incrementAndGet();
        if (buffer) {
            synchronized (budgetLock) {
                buffered += bytes.length;
            }
        }
    }

    private void awaitBudget() {
        synchronized (budgetLock) {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
            while (buffered > BUDGET_BYTES && !closed) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return;
                }
                try {
                    budgetLock.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void release(Entry entry) {
        byte[] bytes = entry.bytes;
        if (bytes != null) {
            synchronized (budgetLock) {
                buffered -= bytes.length;
                budgetLock.notifyAll();
            }
        }
    }

    private static List<String> targets(ClassNode mixin) {
        List<String> out = new ArrayList<>(2);
        if (mixin.invisibleAnnotations != null) {
            addTargets(mixin.invisibleAnnotations, out);
        }
        return out;
    }

    private static List<String> innerClasses(ClassNode mixin) {
        List<String> out = new ArrayList<>();
        if (mixin.innerClasses != null) {
            for (var inner : mixin.innerClasses) {
                if (inner.name != null) {
                    out.add(inner.name);
                }
            }
        }
        return out;
    }

    private static void addTargets(List<AnnotationNode> annotations, List<String> out) {
        for (AnnotationNode a : annotations) {
            if (!MIXIN_DESC.equals(a.desc) || a.values == null) {
                continue;
            }
            for (int i = 0; i + 1 < a.values.size(); i += 2) {
                Object key = a.values.get(i);
                Object value = a.values.get(i + 1);
                if (("value".equals(key) || "targets".equals(key)) && value instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Type type && type.getSort() == Type.OBJECT) {
                            out.add(type.getInternalName());
                        } else if (o instanceof String s && !s.isEmpty()) {
                            out.add(s.replace('.', '/'));
                        }
                    }
                }
            }
        }
    }

    private static boolean saysHow() {
        try {
            org.spongepowered.asm.service.IClassBytecodeProvider.class.getMethod("getClassNode", String.class, boolean.class, int.class);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    // For a Mixin that does not say how it reads.
    public ClassNode take(String name) {
        return take(name, PLAIN);
    }

    public ClassNode take(String name, int flags) {
        if (closed) {
            return null;
        }
        Entry entry = entries.remove(name.replace('.', '/'));
        if (entry == null) {
            notQueued.incrementAndGet();
            return null;
        }
        int state = entry.state.get();
        if (state == NEW && entry.state.compareAndSet(NEW, CLAIMED)) {
            inline.incrementAndGet();
            fetch(entry, false);
            if (entry.mixin && entry.node != null) {
                for (String target : targets(entry.node)) {
                    submit(target, PLAIN, false);
                }
                for (String inner : innerClasses(entry.node)) {
                    submit(inner, PLAIN, false);
                }
            }
        } else if (state != DONE && entry.state.get() != DONE) {
            // Do not wait for the worker: it may need the lock this thread holds.
            busy.incrementAndGet();
            return null;
        } else {
            release(entry);
            served.incrementAndGet();
        }
        byte[] bytes = entry.bytes;
        ClassNode node = entry.node;
        if (bytes == null || node == null) {
            return null;
        }
        if (verify) {
            byte[] fresh;
            try {
                fresh = loader.buildTransformedClassNodeFor(entry.name.replace('/', '.'));
            } catch (Throwable t) {
                fresh = null;
            }
            if (fresh == null || !Arrays.equals(fresh, bytes)) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: prefetched bytes of {} differ from a fresh read ({} vs {} bytes)", name, bytes.length, fresh == null ? -1 : fresh.length);
                return null;
            }
        }
        if (entry.flags == flags) {
            return node;
        }
        ClassNode reparsed = new ClassNode();
        new MixinClassReader(bytes, entry.name.replace('/', '.')).accept(reparsed, flags);
        return reparsed;
    }

    private MethodHandle processorGetter, configsGetter, pendingGetter;

    public boolean prepared() {
        try {
            Object transformer = MixinWrappers.unwrapped(MixinEnvironment.getCurrentEnvironment().getActiveTransformer());
            if (transformer == null) {
                return false;
            }
            if (processorGetter == null) {
                var lookup = Internals.lookup();
                Class<?> processorClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor", false, Config.class.getClassLoader());
                processorGetter = lookup.findGetter(transformer.getClass(), "processor", processorClass);
                configsGetter = lookup.findGetter(processorClass, "configs", List.class);
                pendingGetter = lookup.findGetter(processorClass, "pendingConfigs", List.class);
            }
            Object processor = processorGetter.invoke(transformer);
            return !((List<?>) configsGetter.invoke(processor)).isEmpty() && ((List<?>) pendingGetter.invoke(processor)).isEmpty()
                    && Mixins.getUnvisitedCount() == 0;
        } catch (Throwable t) {
            return true;
        }
    }

    public void finish() {
        if (closed) {
            return;
        }
        closed = true;
        // No interrupts: one during a read would close the jar's channel for everyone.
        pool.shutdown();
        int unused = entries.size();
        entries.clear();
        synchronized (budgetLock) {
            buffered = 0;
            budgetLock.notifyAll();
        }
        StartupTimeline.mark(String.format("mixin.prefetch.end (%d ms; %d classes read on %d ms of worker time, %d failed; Mixin took %d ready, %d not started, %d in progress, %d not prefetched; %d unused)",
                (System.nanoTime() - startNanos) / 1_000_000L, fetched.get(), workerNanos.get() / 1_000_000L, failed.get(),
                served.get(), inline.get(), busy.get(), notQueued.get(), unused));
    }
}
