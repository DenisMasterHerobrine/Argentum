package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.discovery.EarlyJars;
import dev.denismasterherobrine.argentum.launch.patch.MixinMetadataPatch;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.MixinService;

final class MixinAhead {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String DEFERRED = "net.neoforged.fml.loading.mixin.DeferredMixinConfigRegistration";

    private final MethodHandle gsonNew;
    private final MethodHandle fromJson;
    private final Class<?> configClass;
    private final Class<?> refmapClass;
    private final MethodHandle refmapName;
    private final java.lang.reflect.Field orderField;
    private final MethodHandle orderCounter;
    private final ClassLoader gameLoader;
    private final boolean verify;

    private final Map<String, FutureTask<Object>> configs = new ConcurrentHashMap<>();
    private final Map<String, FutureTask<Object>> refmaps = new ConcurrentHashMap<>();
    private final Set<String> absentRefmaps = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Object> taken = new ThreadLocal<>();
    private final AtomicInteger usedConfigs = new AtomicInteger();
    private final AtomicInteger usedRefmaps = new AtomicInteger();
    private final AtomicInteger skippedLookups = new AtomicInteger();
    private int order;

    private MixinAhead(boolean verify) throws Throwable {
        MethodHandles.Lookup l = Internals.lookup();
        ClassLoader cl = Config.class.getClassLoader();
        Class<?> gson = Class.forName("org.spongepowered.include.com.google.gson.Gson", true, cl);
        this.gsonNew = l.findConstructor(gson, MethodType.methodType(void.class));
        this.fromJson = l.findVirtual(gson, "fromJson", MethodType.methodType(Object.class, Reader.class, Class.class));
        this.configClass = Class.forName(MixinMetadataPatch.CONFIG, true, cl);
        this.refmapClass = Class.forName(MixinMetadataPatch.REFERENCE_MAPPER, true, cl);
        this.refmapName = l.findGetter(configClass, "refMapperConfig", String.class);
        this.orderField = configClass.getDeclaredField("order");
        this.orderCounter = l.findStaticGetter(configClass, "configOrder", int.class);
        this.gameLoader = Thread.currentThread().getContextClassLoader();
        this.verify = verify;
    }

    static void start(LaunchConfig config) {
        if (!config.feature("parallel_mixin_metadata") || !MixinMetadataPatch.isPatched(MixinMetadataPatch.CONFIG)
                || !MixinMetadataPatch.isPatched(MixinMetadataPatch.REFERENCE_MAPPER)) {
            return;
        }
        try {
            List<String> names = registered();
            if (names.isEmpty()) {
                return;
            }
            MixinAhead ahead = new MixinAhead(config.verify);
            ahead.order = (int) ahead.orderCounter.invoke();
            for (String name : new LinkedHashSet<>(names)) {
                ahead.configs.put(name, new FutureTask<>(() -> ahead.readConfig(name)));
            }
            for (String name : new LinkedHashSet<>(names)) {
                FutureTask<Object> task = ahead.configs.get(name);
                EarlyJars.pool().execute(() -> ahead.run(task));
            }
            if (MixinMetadataPatch.hook(MixinMetadataPatch.CONFIG, ahead::configHook)) {
                MixinMetadataPatch.hook(MixinMetadataPatch.REFERENCE_MAPPER, ahead::refmapHook);
            }
        } catch (Throwable t) {
            LOG.info("Mixin parses its configs itself ({})", t.toString());
        }
    }

    private static List<String> registered() throws Throwable {
        Class<?> deferred = Class.forName(DEFERRED, true, net.neoforged.fml.loading.FMLLoader.class.getClassLoader());
        MethodHandles.Lookup l = Internals.lookup();
        List<?> infos = (List<?>) l.findStaticGetter(deferred, "mixinConfigs", List.class).invoke();
        Class<?> info = Class.forName(DEFERRED + "$ConfigInfo", false, deferred.getClassLoader());
        MethodHandle fileName = l.findVirtual(info, "fileName", MethodType.methodType(String.class));
        List<String> names = new ArrayList<>(infos.size());
        for (Object i : infos) {
            names.add((String) fileName.invoke(i));
        }
        return names;
    }

    private void run(FutureTask<Object> task) {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(gameLoader);
        try {
            task.run();
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    private Object parse(String name, Class<?> type) throws Throwable {
        IMixinService service = MixinService.getService();
        InputStream resource = service.getResourceAsStream(name);
        if (resource == null) {
            return null;
        }
        try (Reader reader = new InputStreamReader(resource)) {
            return fromJson.invoke(gsonNew.invoke(), reader, type);
        }
    }

    private Object readConfig(String name) {
        try {
            Object config = parse(name, configClass);
            if (config != null) {
                String refmap = (String) refmapName.invoke(config);
                if (refmap != null) {
                    FutureTask<Object> task = new FutureTask<>(() -> readRefmap(refmap));
                    if (refmaps.putIfAbsent(refmap, task) == null) {
                        EarlyJars.pool().execute(() -> run(task));
                    }
                }
            }
            return config;
        } catch (Throwable t) {
            return null;
        }
    }

    private Object readRefmap(String name) {
        try {
            Object refmap = parse(name, refmapClass);
            if (refmap == null) {
                absentRefmaps.add(name);
            }
            return refmap;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object result(FutureTask<Object> task) {
        if (task == null) {
            return null;
        }
        task.run();
        try {
            return task.get();
        } catch (Exception e) {
            return null;
        }
    }

    private Object configHook(Object a, Object b) {
        if (a instanceof IMixinService) {
            Object config = result(configs.remove((String) b));
            taken.set(config);
            return config == null ? null : InputStream.nullInputStream();
        }
        if (b instanceof String name) {
            Object config = taken.get();
            taken.remove();
            if (config != null && verify) {
                check(config, name, configClass);
            }
            if (config != null) {
                usedConfigs.incrementAndGet();
            }
            return config;
        }
        if (a != null) {
            try {
                Internals.setIntField(a, orderField, order++);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
        return null;
    }

    private Object refmapHook(Object a, Object b) {
        String name = (String) b;
        if (a instanceof IMixinService service) {
            Object refmap = result(refmaps.remove(name));
            taken.set(refmap);
            if (refmap != null) {
                return InputStream.nullInputStream();
            }
            if (absentRefmaps.contains(name)) {
                skippedLookups.incrementAndGet();
                return Boolean.FALSE;
            }
            InputStream stream = service.getResourceAsStream(name);
            if (stream == null) {
                absentRefmaps.add(name);
                return Boolean.FALSE;
            }
            return stream;
        }
        Object refmap = taken.get();
        taken.remove();
        if (refmap != null) {
            usedRefmaps.incrementAndGet();
            if (verify) {
                check(refmap, name, refmapClass);
            }
        }
        return refmap;
    }

    private void check(Object ahead, String name, Class<?> type) {
        try {
            Object fresh = parse(name, type);
            String a = describe(ahead, 0);
            String b = describe(fresh, 0);
            if (!a.equals(b)) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: {} was parsed differently ahead of time: {} / {}", name, a, b);
            }
        } catch (Throwable t) {
            LOG.error("Could not check {}", name, t);
        }
    }

    private static String describe(Object o, int depth) throws Throwable {
        if (o == null || depth > 6 || !o.getClass().getName().startsWith("org.spongepowered.")) {
            return o instanceof Map<?, ?> m ? new java.util.TreeMap<>(m).toString() : String.valueOf(o);
        }
        StringBuilder sb = new StringBuilder(o.getClass().getSimpleName()).append('{');
        for (java.lang.reflect.Field f : o.getClass().getDeclaredFields()) {
            if ((f.getModifiers() & (java.lang.reflect.Modifier.STATIC | java.lang.reflect.Modifier.TRANSIENT)) == 0 && !f.isSynthetic()
                    && !org.slf4j.Logger.class.isAssignableFrom(f.getType()) && !f.getType().getName().endsWith(".ILogger")) {
                sb.append(f.getName()).append('=').append(describe(Internals.lookup().unreflectGetter(f).invoke(o), depth + 1)).append(' ');
            }
        }
        return sb.append('}').toString();
    }

    static final class NodeWithInfo extends ClassNode {
        volatile Object info;

        NodeWithInfo() {
            super(org.objectweb.asm.Opcodes.ASM9);
        }
    }

    private static volatile MethodHandle classInfoNew;

    static boolean prepareClassInfos(LaunchConfig config) {
        if (!config.feature("parallel_mixin_metadata") || !MixinMetadataPatch.isPatched(MixinMetadataPatch.CLASS_INFO)
                || Boolean.getBoolean("mixin.debug.profiler") || Boolean.getBoolean("mixin.debug")) {
            return false;
        }
        try {
            Class<?> c = Class.forName(MixinMetadataPatch.CLASS_INFO, true, Config.class.getClassLoader());
            classInfoNew = Internals.lookup().findConstructor(c, MethodType.methodType(void.class, ClassNode.class));
            boolean verify = config.verify;
            return MixinMetadataPatch.hook(MixinMetadataPatch.CLASS_INFO, (node, none) -> {
                if (!(node instanceof NodeWithInfo prepared) || prepared.info == null) {
                    return null;
                }
                Object info = prepared.info;
                prepared.info = null;
                if (verify) {
                    checkInfo(info, prepared);
                    return null;
                }
                return info;
            });
        } catch (Throwable t) {
            LOG.info("Mixin makes the metadata of target classes itself ({})", t.toString());
            return false;
        }
    }

    static void makeInfo(NodeWithInfo node) {
        try {
            node.info = classInfoNew.invoke((ClassNode) node);
        } catch (Throwable t) {
            // Mixin makes it itself
        }
    }

    private static void checkInfo(Object info, ClassNode node) {
        try {
            Object fresh = classInfoNew.invoke(node);
            for (String f : new String[] {"name", "superName", "interfaces", "initialisers", "methods", "fields", "access", "isInner", "outerName",
                    "isProbablyStatic", "isInterface", "nestHost", "nestMembers"}) {
                java.lang.reflect.Field field = info.getClass().getDeclaredField(f);
                MethodHandle get = Internals.lookup().unreflectGetter(field);
                Object a = get.invoke(info);
                Object b = get.invoke(fresh);
                String x = a instanceof Set<?> s ? new java.util.TreeSet<>(s.stream().map(String::valueOf).toList()).toString() : String.valueOf(a);
                String y = b instanceof Set<?> s ? new java.util.TreeSet<>(s.stream().map(String::valueOf).toList()).toString() : String.valueOf(b);
                if (!x.equals(y)) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: metadata of {} made ahead of time differs in {}: {} / {}", node.name, f, x, y);
                }
            }
        } catch (Throwable t) {
            LOG.error("Could not check the metadata of {}", node.name, t);
        }
    }
}
