package dev.denismasterherobrine.argentum.launch.cache;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.MixinSession;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.patch.AccessTransformerIndex;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;

public final class ClassCache {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    private static final int FORMAT = 3;

    private enum Rule { PURE, ACCESS_TRANSFORMER, MIXIN, UNCHANGED_ONLY, NEVER_CLAIMS }

    private static volatile ClassCache instance;

    private final ClassCacheStore store;
    private final Object pluginHandler;
    private final Object transformStore;
    private final Object auditTrail;
    private final MethodHandle computeSet;
    private final MethodHandle needsTransforming;
    private final Map<String, Rule> pluginRules = new HashMap<>();
    private final Map<String, Long> pluginFingerprints = new HashMap<>();
    private static final Map<String, String> UNCHANGED_ONLY_MARKERS = Map.of("jasione", "me/decce/jasione/");
    private final Map<String, List<Object>> transformersByClass;
    private final MixinCacheSupport mixin;
    private final Silicium silicium;
    private Jasione jasione;
    private final boolean verify;
    private final boolean hotLambdaFix = LaunchConfig.get().feature("mod_runtime_fixes");
    private volatile boolean active = true;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong stored = new AtomicLong();
    private final AtomicLong mixinHits = new AtomicLong();
    private final AtomicLong recordsReplayed = new AtomicLong();
    private final Map<String, AtomicLong> uncacheableNanos = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ThreadLocal<Long> lastTransformNanos = ThreadLocal.withInitial(() -> 0L);

    private void notKept(String why, String name) {
        uncacheable.computeIfAbsent(why, k -> new AtomicLong()).incrementAndGet();
        uncacheableNanos.computeIfAbsent(why, k -> new AtomicLong()).addAndGet(lastTransformNanos.get());
        slow(name, why, lastTransformNanos.get());
    }

    private record Slow(String name, String why, long nanos) {}

    private final java.util.PriorityQueue<Slow> slowest = new java.util.PriorityQueue<>(java.util.Comparator.comparingLong(Slow::nanos));

    private void slow(String name, String why, long nanos) {
        if (nanos < 3_000_000L) {
            return;
        }
        synchronized (slowest) {
            slowest.add(new Slow(name, why, nanos));
            if (slowest.size() > 16) {
                slowest.poll();
            }
        }
    }
    private final AtomicLong missNanos = new AtomicLong();
    private final AtomicLong missInputChanged = new AtomicLong();
    private final AtomicLong missKeyChanged = new AtomicLong();

    private static String claimsSummary(EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>> claims) {
        StringBuilder sb = new StringBuilder();
        claims.forEach((phase, plugins) -> {
            for (ILaunchPluginService p : plugins) {
                sb.append(p.name()).append(':').append(phase.name().charAt(0)).append(' ');
            }
        });
        return sb.toString().trim();
    }
    private final AtomicLong bytesHits = new AtomicLong();
    private final AtomicLong verifyChecked = new AtomicLong();
    private final Map<String, AtomicLong> uncacheable = new ConcurrentHashMap<>();
    private final Map<String, Long> hierarchyHashes = new ConcurrentHashMap<>(1 << 16);
    private final long loadNanos;
    private final int initialSize;

    private ClassCache(ClassCacheStore store, long loadNanos, Object pluginHandler, Object transformStore, Object auditTrail, MethodHandle computeSet,
                       MethodHandle needsTransforming, Map<String, List<Object>> transformersByClass, MixinCacheSupport mixin, Silicium silicium,
                       boolean verify) {
        this.store = store;
        this.initialSize = store.size();
        this.loadNanos = loadNanos;
        this.pluginHandler = pluginHandler;
        this.transformStore = transformStore;
        this.auditTrail = auditTrail;
        this.computeSet = computeSet;
        this.needsTransforming = needsTransforming;
        this.transformersByClass = transformersByClass;
        this.mixin = mixin;
        this.silicium = silicium;
        this.verify = verify;
    }

    public static void install(ClassLoader gameLoader) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || instance != null) {
            return;
        }
        if (!config.feature("class_cache")) {
            if (ClassPreloader.enabled()) {
                try {
                    ClassTransformerHook.install(gameLoader, args -> {
                        if ("classloading".equals(args[3]) && ((byte[]) args[1]).length > 0) {
                            ClassPreloader.record((String) args[2]);
                        }
                        declineOnPreloader((String) args[2]);
                        return null;
                    });
                } catch (Throwable t) {
                    LOG.info("Class preloading cannot record loaded classes ({})", t.toString());
                }
            }
            return;
        }
        long start = System.nanoTime();
        try {
            MethodHandles.Lookup lookup = Internals.lookup();
            Object transformer = Internals.getField(gameLoader, gameLoader.getClass(), "classTransformer",
                    Class.forName("cpw.mods.modlauncher.ClassTransformer", false, Launcher.class.getClassLoader()));
            Class<?> ctClass = transformer.getClass();
            Class<?> phClass = Class.forName("cpw.mods.modlauncher.LaunchPluginHandler", false, ctClass.getClassLoader());
            Class<?> tsClass = Class.forName("cpw.mods.modlauncher.TransformStore", false, ctClass.getClassLoader());
            Class<?> atClass = Class.forName("cpw.mods.modlauncher.TransformerAuditTrail", false, ctClass.getClassLoader());
            Object pluginHandler = lookup.findGetter(ctClass, "pluginHandler", phClass).invoke(transformer);
            Object store = lookup.findGetter(ctClass, "transformers", tsClass).invoke(transformer);
            Object audit = lookup.findGetter(ctClass, "auditTrail", atClass).invoke(transformer);
            MethodHandle computeSet = lookup.findVirtual(phClass, "computeLaunchPluginTransformerSet",
                    MethodType.methodType(EnumMap.class, Type.class, boolean.class, String.class, atClass));
            MethodHandle needs = lookup.findVirtual(tsClass, "needsTransforming", MethodType.methodType(boolean.class, String.class));
            Map<String, List<Object>> transformers = transformersByClass(lookup, store);
            MixinCacheSupport mixinSupport = null;
            if (config.feature("class_cache_mixin")) {
                try {
                    mixinSupport = new MixinCacheSupport();
                } catch (Throwable t) {
                    LOG.info("Class cache keeps no classes that mixins change: Mixin internals differ ({})", t.toString());
                }
            }
            Silicium silicium = Silicium.find(transformers);
            Path dir = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("classes");
            long env = environmentHash(pluginHandler, lookup, phClass);
            ClassCacheStore cacheStore = ClassCacheStore.open(dir, env, EarlyCache.takeStore());
            ClassCache cache = new ClassCache(cacheStore, System.nanoTime() - start, pluginHandler, store, audit, computeSet, needs, transformers,
                    mixinSupport, silicium, config.verify);
            cache.configureRules(pluginHandler, lookup, phClass);
            ClassTransformerHook.install(gameLoader, cache::hook);
            instance = cache;
            StartupTimeline.addSection(cache::report);
            StartupTimeline.onFinish(() -> {
                cache.hierarchyKnown();
                cacheStore.flush(false, 30_000);
            });
            Runtime.getRuntime().addShutdownHook(new Thread(() -> cacheStore.flush(true, 15_000), "argentum-class-cache-shutdown"));
            StartupTimeline.mark(String.format(Locale.ROOT, "class_cache.open (%d classes, %d MB, %d ms)", cacheStore.size(),
                    cacheStore.loadedBytes() >> 20, (System.nanoTime() - start) / 1_000_000));
        } catch (Throwable t) {
            LOG.warn("Class cache unavailable (ModLauncher internals differ); classes are transformed as usual", t);
        }
    }

    private static Map<String, List<Object>> transformersByClass(MethodHandles.Lookup lookup, Object store) throws Throwable {
        ClassLoader cl = store.getClass().getClassLoader();
        Class<?> listClass = Class.forName("cpw.mods.modlauncher.TransformList", false, cl);
        Class<?> labelClass = Class.forName("cpw.mods.modlauncher.TransformTargetLabel", false, cl);
        Map<?, ?> lists = (Map<?, ?>) lookup.findGetter(store.getClass(), "transformers", Map.class).invoke(store);
        MethodHandle listMap = lookup.findGetter(listClass, "transformers", Map.class);
        MethodHandle labelClassName = lookup.findGetter(labelClass, "className", Type.class);
        Class<?> holderClass = Class.forName("cpw.mods.modlauncher.TransformerHolder", false, cl);
        Class<?> transformerApi = Class.forName("cpw.mods.modlauncher.api.ITransformer", false, cl);
        MethodHandle wrapped = lookup.findGetter(holderClass, "wrapped", transformerApi);
        Map<String, List<Object>> byClass = new HashMap<>();
        for (Object list : lists.values()) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) listMap.invoke(list)).entrySet()) {
                Type type = (Type) labelClassName.invoke(e.getKey());
                List<Object> forClass = byClass.computeIfAbsent(type.getInternalName(), k -> new ArrayList<>());
                for (Object t : (List<?>) e.getValue()) {
                    while (holderClass.isInstance(t)) {
                        t = wrapped.invoke(t);
                    }
                    if (!forClass.contains(t)) {
                        forClass.add(t);
                    }
                }
            }
        }
        return byClass;
    }

    private void configureRules(Object pluginHandler, MethodHandles.Lookup lookup, Class<?> phClass) throws Throwable {
        Map<?, ?> plugins = (Map<?, ?>) lookup.findGetter(phClass, "plugins", Map.class).invoke(pluginHandler);
        for (Map.Entry<?, ?> e : plugins.entrySet()) {
            String name = (String) e.getKey();
            ILaunchPluginService plugin = (ILaunchPluginService) e.getValue();
            Rule rule = switch (name) {
                case "runtimedistcleaner" -> Rule.PURE;
                case "connector_pre_launch" -> Rule.PURE;
                case "accesstransformer" -> Rule.ACCESS_TRANSFORMER;
                case "mixin" -> Rule.MIXIN;
                case "slf4jfixer", CacheLaunchPlugin.NAME -> Rule.NEVER_CLAIMS;
                case "jasione" -> Rule.UNCHANGED_ONLY;
                default -> null;
            };
            if (rule != null) {
                pluginRules.put(name, rule);
                if (rule == Rule.UNCHANGED_ONLY) {
                    long fp = ClassBytes.mix(Fingerprints.codeSource(plugin.getClass()), Fingerprints.configFiles(name));
                    if (name.equals("jasione")) {
                        fp = ClassBytes.mix(fp, dev.denismasterherobrine.argentum.launch.patch.ServiceModPatches.jasionePatched() ? 1 : 0);
                        jasione = Jasione.find(plugin);
                    }
                    pluginFingerprints.put(name, fp);
                } else if (rule == Rule.PURE && !name.equals("runtimedistcleaner")) {
                    pluginFingerprints.put(name, Fingerprints.codeSource(plugin.getClass()));
                }
            }
        }
    }

    private static long environmentHash(Object pluginHandler, MethodHandles.Lookup lookup, Class<?> phClass) throws Throwable {
        long h = 0x0123456789ABCDEFL;
        h = ClassBytes.mixStrong(h, "format-" + FORMAT);
        h = ClassBytes.mixStrong(h, String.valueOf(ClassCache.class.getPackage().getImplementationVersion()));
        h = ClassBytes.mix(h, Fingerprints.codeSource(ClassCache.class));
        h = ClassBytes.mixStrong(h, System.getProperty("java.vm.version"));
        h = ClassBytes.mixStrong(h, String.valueOf(Launcher.class.getPackage().getImplementationVersion()));
        h = ClassBytes.mix(h, Fingerprints.codeSource(Launcher.class));
        h = ClassBytes.mix(h, Fingerprints.codeSource(FMLLoader.class));
        h = ClassBytes.mix(h, Fingerprints.codeSource(MixinEnvironment.class));
        h = ClassBytes.mix(h, Fingerprints.codeSource(ClassReader.class));
        h = ClassBytes.mixStrong(h, String.valueOf(FMLLoader.getDist()));
        h = ClassBytes.mixStrong(h, "mod_runtime_fixes=" + LaunchConfig.get().feature("mod_runtime_fixes"));
        try {
            h = ClassBytes.mixStrong(h, FMLLoader.versionInfo().neoForgeVersion());
            h = ClassBytes.mixStrong(h, FMLLoader.versionInfo().mcVersion());
        } catch (Throwable ignored) {
            // covered by the loader jars above
        }
        Map<?, ?> plugins = (Map<?, ?>) lookup.findGetter(phClass, "plugins", Map.class).invoke(pluginHandler);
        for (Object name : new TreeMap<>(plugins).keySet()) {
            h = ClassBytes.mixStrong(h, (String) name);
            h = ClassBytes.mixStrong(h, plugins.get(name).getClass().getName());
        }
        for (String prop : new java.util.TreeSet<>(System.getProperties().stringPropertyNames())) {
            if (prop.startsWith("mixin.")) {
                h = ClassBytes.mixStrong(h, prop + "=" + System.getProperty(prop));
            }
        }
        return h;
    }

    private static final int COMPUTING_FRAMES = 2;

    private static int reasonId(String reason) {
        return switch (reason) {
            case "classloading" -> 0;
            case "mixin" -> 1;
            case "computing_frames" -> COMPUTING_FRAMES;
            default -> -1;
        };
    }

    private static final class Plan {
        long key;
        boolean mixinClaims;
        boolean duringMixin;
        boolean unchangedOnly;
        String unchangedMarker;
        boolean jasione;
        boolean silicium;
        List<Object> mixins;
        List<MixinCacheSupport.Recorder> recorders = List.of();
        String why;
    }

    private Object hook(Object[] args) {
        byte[] input = (byte[]) args[1];
        String name = (String) args[2];
        String reason = (String) args[3];
        int reasonId = reasonId(reason);
        if (reasonId == 0 && input.length > 0) {
            ClassPreloader.record(name);
        }
        if (!active || input.length == 0 || reasonId < 0) {
            declineOnPreloader(name);
            return null;
        }
        String internal = name.replace('.', '/');
        Type type = Type.getObjectType(internal);
        Plan plan;
        long inputHash;
        String uncachedWhy = null;
        EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>> claims;
        try {
            @SuppressWarnings("unchecked")
            EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>> found =
                    (EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>>) computeSet.invoke(pluginHandler, type, false, reason, auditTrail);
            claims = found;
            boolean needs = (boolean) needsTransforming.invoke(transformStore, internal);
            if (claims.isEmpty() && !needs) {
                return input;
            }
            plan = plan(internal, name, reasonId, claims, needs);
            if (plan.why != null) {
                uncacheable.computeIfAbsent(plan.why, k -> new AtomicLong()).incrementAndGet();
                uncachedWhy = plan.why;
            }
        } catch (Throwable t) {
            disable(t);
            declineOnPreloader(name);
            return null;
        }
        if (uncachedWhy != null) {
            declineOnPreloader(name);
            long t0 = System.nanoTime();
            byte[] out = original(args, input, name, reason);
            long spent = System.nanoTime() - t0;
            uncacheableNanos.computeIfAbsent(uncachedWhy, k -> new AtomicLong()).addAndGet(spent);
            slow(name, uncachedWhy, spent);
            return hotLambdas(internal, reasonId) ? fixHotLambdas(out) : out;
        }
        try {
            inputHash = ClassBytes.hash(input);
            plan.key = ClassBytes.mix(ClassBytes.mix(plan.key, reasonId), 0x5bd1e995L);
            ClassCacheStore.Entry e = store.get(name, reasonId);
            if (e != null && e.inputHash == inputHash && e.keyHash == plan.key && !verify) {
                byte[] out = serve(e, input, plan, type, reason);
                if (out != null) {
                    return out;
                }
            } else if (e != null && !e.ofThisLaunch() && !verify) {
                if (e.inputHash != inputHash) {
                    missInputChanged.incrementAndGet();
                } else {
                    long n = missKeyChanged.incrementAndGet();
                    if (n <= 10) {
                        LOG.debug("Class cache: {} was kept under another key (mixins: {}, plugins: {})", name,
                                plan.mixins == null ? "-" : plan.mixins.size(), claimsSummary(claims));
                    }
                }
            }
        } catch (Throwable t) {
            disable(t);
            declineOnPreloader(name);
            return null;
        }
        if (verify || plan.mixinClaims) {
            declineOnPreloader(name);
        }
        long t0 = System.nanoTime();
        byte[] out = original(args, input, name, reason);
        long spent = System.nanoTime() - t0;
        missNanos.addAndGet(spent);
        if (hotLambdas(internal, reasonId)) {
            out = fixHotLambdas(out);
        }
        try {
            lastTransformNanos.set(spent);
            record(plan, name, reasonId, input, inputHash, out);
        } catch (Throwable t) {
            disable(t);
        }
        return out;
    }

    private static void declineOnPreloader(String name) {
        if (ClassPreloader.onWorker() && !dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler.knownUntargeted(name)) {
            throw ClassPreloader.Declined.INSTANCE;
        }
    }

    private static byte[] original(Object[] args, byte[] input, String name, String reason) {
        try {
            return (byte[]) ClassTransformerHook.original.invoke(args[0], input, name, reason);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private boolean hotLambdas(String internal, int reasonId) {
        return hotLambdaFix && silicium != null && reasonId == 0 && internal.equals(Silicium.HOT_LAMBDA_CLASS);
    }

    private static byte[] fixHotLambdas(byte[] out) {
        if (out == null || out.length == 0) {
            return out;
        }
        try {
            byte[] fixed = Silicium.restoreHotLambdas(out);
            if (fixed != out) {
                StartupTimeline.mark("compat.silicium.hot_lambdas restored (" + Silicium.HOT_LAMBDA_CLASS + ")");
            }
            return fixed;
        } catch (Throwable t) {
            LOG.debug("Could not restore the lambdas of {}", Silicium.HOT_LAMBDA_CLASS, t);
            return out;
        }
    }

    private Plan plan(String internal, String dotted, int reasonId, EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>> claims, boolean needs)
            throws Throwable {
        Plan plan = new Plan();
        long key = 0x6A09E667F3BCC909L;
        for (Map.Entry<ILaunchPluginService.Phase, List<ILaunchPluginService>> e : claims.entrySet()) {
            for (ILaunchPluginService plugin : e.getValue()) {
                String pluginName = plugin.name();
                Rule rule = pluginRules.get(pluginName);
                if (rule == null) {
                    plan.why = "launch plugin " + pluginName;
                    return plan;
                }
                if (pluginName.equals("runtimedistcleaner")) {
                    continue;
                }
                if (rule == Rule.MIXIN && (dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler.knownUntargeted(dotted)
                        || reasonId == COMPUTING_FRAMES && dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler.leavesFrameReads())) {
                    continue;
                }
                key = ClassBytes.mixStrong(ClassBytes.mix(key, e.getKey().ordinal()), pluginName);
                switch (rule) {
                    case ACCESS_TRANSFORMER -> {
                        long fp = AccessTransformerIndex.fingerprint(internal);
                        if (fp == 0) {
                            plan.why = "access transformers not indexed";
                            return plan;
                        }
                        key = ClassBytes.mix(key, fp);
                    }
                    case MIXIN -> plan.mixinClaims = true;
                    case UNCHANGED_ONLY -> {
                        if (jasione != null && pluginName.equals("jasione")) {
                            plan.jasione = true;
                        } else {
                            plan.unchangedOnly = true;
                            plan.unchangedMarker = UNCHANGED_ONLY_MARKERS.get(pluginName);
                        }
                        key = ClassBytes.mix(key, pluginFingerprints.getOrDefault(pluginName, 0L));
                    }
                    case NEVER_CLAIMS -> {
                        plan.why = "launch plugin " + pluginName;
                        return plan;
                    }
                    case PURE -> key = ClassBytes.mix(key, pluginFingerprints.getOrDefault(pluginName, 0L));
                }
            }
        }
        if (needs) {
            List<Object> transformers = transformersByClass.get(internal);
            if (transformers == null || transformers.isEmpty()) {
                plan.why = "transformer not indexed";
                return plan;
            }
            for (Object t : transformers) {
                String cls = t.getClass().getName();
                if (cls.startsWith("net.neoforged.neoforge.coremods.")) {
                    key = ClassBytes.mixStrong(key, cls);
                } else if (cls.startsWith("net.neoforged.coremod.transformer.CoreMod")) {
                    long script = ScriptCoremods.key(t);
                    if (script == 0) {
                        plan.why = "coremod " + cls;
                        return plan;
                    }
                    key = ClassBytes.mix(ClassBytes.mixStrong(key, cls), script);
                } else if (cls.equals("org.sinytra.connector.ConnectorCoremods$BaseTransformer")) {
                    key = ClassBytes.mix(ClassBytes.mixStrong(key, cls), Fingerprints.codeSource(t.getClass()));
                    key = ClassBytes.mixStrong(key, String.valueOf(((cpw.mods.modlauncher.api.ITransformer<?>) t).targets()));
                } else if (silicium != null && silicium.is(t)) {
                    int flags = silicium.flags(internal);
                    key = ClassBytes.mix(ClassBytes.mixStrong(key, cls), flags);
                    key = ClassBytes.mix(key, silicium.fingerprint);
                    plan.silicium = true;
                } else {
                    plan.why = "coremod " + cls;
                    return plan;
                }
            }
        }
        if (plan.mixinClaims) {
            if (mixin == null) {
                plan.why = "mixin (class_cache_mixin off)";
                return plan;
            }
            if (!mixin.settled()) {
                if (!dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler.heldByCurrentThread() || !mixin.passesUntouched(dotted)) {
                    plan.why = "mixin (configs not prepared yet)";
                    return plan;
                }
                plan.duringMixin = true;
                plan.key = ClassBytes.mix(key, 0x6D6978696EL);
                return plan;
            }
            if (!mixin.extensionsKnown()) {
                plan.why = "mixin extension " + mixin.blockingExtension();
                return plan;
            }
            if (!ScanIndexer.complete()) {
                plan.why = "mixin (scan index not complete)";
                return plan;
            }
            List<Object> mixins = mixin.mixinsFor(dotted);
            if (mixins == null) {
                plan.why = "mixin (no processor)";
                return plan;
            }
            if (mixin.nestHost(dotted)) {
                plan.why = "mixin (nest host of inner classes of mixins)";
                return plan;
            }
            if (!mixins.isEmpty() && mixin.extensionExcludes(internal)) {
                plan.why = "mixin (an extension acts on this class beyond it)";
                return plan;
            }
            MixinCacheSupport.ZERO_REASON.remove();
            long mk = mixins.isEmpty() ? 7 : mixin.key(internal, mixins);
            if (mk == 0) {
                String reason = MixinCacheSupport.ZERO_REASON.get();
                plan.why = "mixin: " + (reason != null ? reason : "config plugin or unknown mixin jar");
                return plan;
            }
            plan.mixins = mixins;
            plan.recorders = mixins.isEmpty() ? List.of() : mixin.recorders(mixins);
            key = ClassBytes.mix(key, mk);
        }
        plan.key = key;
        return plan;
    }

    private byte[] serve(ClassCacheStore.Entry e, byte[] input, Plan plan, Type type, String reason) throws Throwable {
        byte[] out;
        if (e.kind == ClassCacheStore.UNCHANGED) {
            out = input;
        } else {
            if (!ScanIndexer.complete()) {
                return null;
            }
            hierarchyKnown();
            out = store.output(e);
            if (out == null || !e.hierarchyChecked && e.depsHash != dependencies(out)) {
                return null;
            }
        }
        Extra extra = e.kind == ClassCacheStore.BYTES ? Extra.read(store.extra(e)) : Extra.NONE;
        if (extra == null) {
            return null;
        }
        if (e.kind == ClassCacheStore.BYTES && !recordsMatch(plan.recorders, extra.records())) {
            return null;
        }
        if (plan.mixinClaims) {
            if (e.kind == ClassCacheStore.BYTES && !plan.duringMixin) {
                if (!mixin.ensureLocalRefs(out)) {
                    return null;
                }
                if (plan.mixins != null && !plan.mixins.isEmpty()) {
                    if (!extra.renames().isEmpty() && !MixinSession.pinned()
                            || !mixin.replay(type.getClassName(), input, out, plan.mixins, extra.renames())) {
                        return null;
                    }
                    mixinHits.incrementAndGet();
                }
            }
            if ("classloading".equals(reason)) {
                MixinCacheSupport.trackLoad(type, reason);
            }
        }
        if (plan.silicium && e.kind == ClassCacheStore.BYTES) {
            silicium.replay(type.getInternalName(), extra.silicium());
        }
        if (!extra.enums().isEmpty()) {
            if (!plan.jasione) {
                return null;
            }
            jasione.replay(type.getClassName(), out, extra.enums());
        }
        // Last: nothing after this may send the class back through the pipeline.
        for (int i = 0; i < extra.records().size(); i++) {
            if (!plan.recorders.get(i).replay(type.getInternalName(), extra.records().get(i).data())) {
                LOG.warn("Class cache: {} could not repeat its record of {}; the class is transformed again", plan.recorders.get(i).name, type.getClassName());
                return null;
            }
            recordsReplayed.incrementAndGet();
        }
        store.touch(e);
        hits.incrementAndGet();
        if (e.kind == ClassCacheStore.BYTES) {
            bytesHits.incrementAndGet();
        }
        return out;
    }

    private void record(Plan plan, String name, int reasonId, byte[] input, long inputHash, byte[] out) throws Throwable {
        if (out == null) {
            return;
        }
        boolean unchanged = out == input || Arrays.equals(out, input);
        List<MixinCacheSupport.Rename> renames = List.of();
        if (verify) {
            checkAgainstStore(plan, name, reasonId, input, inputHash, out, unchanged);
        }
        if (plan.mixinClaims && !plan.duringMixin && (plan.mixins == null || plan.mixins.isEmpty())) {
            // Depends on which classes were transformed before it: never kept.
            notKept("mixin (claimed without a mixin of its own)", name);
            return;
        }
        if (!unchanged) {
            if (plan.unchangedOnly && (plan.unchangedMarker == null || refersTo(out, plan.unchangedMarker))) {
                notKept("rewritten by " + plan.unchangedMarker, name);
                return;
            }
            if (!ScanIndexer.complete()) {
                notKept("scan index not complete", name);
                return;
            }
            if (plan.mixinClaims) {
                String generated = generatedReference(out);
                if (generated != null) {
                    notKept("mixin (refers to " + generated + ")", name);
                    return;
                }
            }
            if (plan.mixinClaims && hasSessionNames(out)) {
                if (!MixinSession.pinned()) {
                    notKept("mixin (session-specific member names)", name);
                    return;
                }
                renames = plan.mixins == null ? List.of() : mixin.renames(plan.mixins, SESSION_NAME);
            }
        }
        List<String> enums = List.of();
        if (!unchanged && plan.jasione) {
            enums = Jasione.enums(out);
            if (enums == null) {
                notKept("rewritten by jasione (holders unknown)", name);
                return;
            }
        }
        List<Record> records = List.of();
        if (!plan.recorders.isEmpty()) {
            records = new ArrayList<>(plan.recorders.size());
            for (MixinCacheSupport.Recorder r : plan.recorders) {
                byte[] data = r.record(name.replace('.', '/'));
                if (data == null || unchanged && data.length > 0) {
                    notKept("mixin (config plugin " + r.name + " has no record of the class)", name);
                    return;
                }
                records.add(new Record(r.name, data));
            }
        }
        long deps = unchanged ? 0 : dependencies(out);
        if (deps == -1) {
            return;
        }
        byte[] extra = unchanged ? new byte[0] : Extra.write(plan.silicium ? silicium.replayData(out) : null, renames, enums, records);
        store.put(new ClassCacheStore.Pending(name, reasonId, inputHash, plan.key, deps,
                unchanged ? ClassCacheStore.UNCHANGED : ClassCacheStore.BYTES, unchanged ? null : out, extra));
        stored.incrementAndGet();
    }

    private record Record(String recorder, byte[] data) {}

    private static boolean recordsMatch(List<MixinCacheSupport.Recorder> recorders, List<Record> records) {
        if (recorders.size() != records.size()) {
            return false;
        }
        for (int i = 0; i < records.size(); i++) {
            if (!recorders.get(i).name.equals(records.get(i).recorder())) {
                return false;
            }
        }
        return true;
    }

    private record Extra(byte[] silicium, List<MixinCacheSupport.Rename> renames, List<String> enums, List<Record> records) {
        static final Extra NONE = new Extra(null, List.of(), List.of(), List.of());

        static byte[] write(byte[] silicium, List<MixinCacheSupport.Rename> renames, List<String> enums, List<Record> records) throws java.io.IOException {
            if (silicium == null && renames.isEmpty() && enums.isEmpty() && records.isEmpty()) {
                return new byte[0];
            }
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeByte(silicium == null ? 0 : silicium.length);
            if (silicium != null) {
                out.write(silicium);
            }
            out.writeShort(renames.size());
            for (MixinCacheSupport.Rename r : renames) {
                out.writeUTF(r.mixin());
                out.writeUTF(r.name());
                out.writeUTF(r.desc());
                out.writeUTF(r.newName());
            }
            out.writeShort(enums.size());
            for (String e : enums) {
                out.writeUTF(e);
            }
            if (!records.isEmpty()) {
                out.writeShort(records.size());
                for (Record r : records) {
                    out.writeUTF(r.recorder());
                    out.writeInt(r.data().length);
                    out.write(r.data());
                }
            }
            return bytes.toByteArray();
        }

        static Extra read(byte[] data) {
            if (data == null) {
                return null;
            }
            if (data.length == 0) {
                return NONE;
            }
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(data))) {
                byte[] silicium = new byte[in.readUnsignedByte()];
                in.readFully(silicium);
                int n = in.readUnsignedShort();
                List<MixinCacheSupport.Rename> renames = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    renames.add(new MixinCacheSupport.Rename(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF()));
                }
                int holders = in.readUnsignedShort();
                List<String> enums = new ArrayList<>(holders);
                for (int i = 0; i < holders; i++) {
                    enums.add(in.readUTF());
                }
                List<Record> records = List.of();
                if (in.available() > 0) {
                    int count = in.readUnsignedShort();
                    records = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        String recorder = in.readUTF();
                        byte[] record = new byte[in.readInt()];
                        in.readFully(record);
                        records.add(new Record(recorder, record));
                    }
                }
                return new Extra(silicium.length == 0 ? null : silicium, renames, enums, records);
            } catch (java.io.IOException e) {
                return null;
            }
        }
    }

    private volatile boolean hierarchyTold;

    private void hierarchyKnown() {
        if (!hierarchyTold && ScanIndexer.complete()) {
            store.hierarchy(ClassHierarchy.fingerprint());
            hierarchyTold = true;
        }
    }

    private void checkAgainstStore(Plan plan, String name, int reasonId, byte[] input, long inputHash, byte[] out, boolean unchanged) {
        ClassCacheStore.Entry e = store.get(name, reasonId);
        if (e == null || e.ofThisLaunch() || e.inputHash != inputHash || e.keyHash != plan.key) {
            return;
        }
        verifyChecked.incrementAndGet();
        byte[] cached = e.kind == ClassCacheStore.UNCHANGED ? input : store.output(e);
        boolean same = cached != null && (unchanged ? e.kind == ClassCacheStore.UNCHANGED
                : (e.kind == ClassCacheStore.BYTES && (Arrays.equals(cached, out) || plan.mixinClaims && MixinNames.equivalent(cached, out))));
        if (!same) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: class cache entry of {} ({}) differs from a fresh transformation: {}", name, ClassCacheStore.REASONS[reasonId],
                    cached == null ? "entry unreadable" : MixinNames.firstDifference(cached, unchanged ? input : out));
            return;
        }
        if (e.kind == ClassCacheStore.BYTES && !plan.recorders.isEmpty()) {
            try {
                Extra extra = Extra.read(store.extra(e));
                boolean sameRecords = extra != null && recordsMatch(plan.recorders, extra.records());
                for (int i = 0; sameRecords && i < plan.recorders.size(); i++) {
                    sameRecords = Arrays.equals(plan.recorders.get(i).record(name.replace('.', '/')), extra.records().get(i).data());
                }
                if (!sameRecords) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: config plugin records kept with {} ({}) differ from what a fresh transformation found", name,
                            ClassCacheStore.REASONS[reasonId]);
                }
            } catch (Throwable t) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: config plugin records of {} could not be compared", name, t);
            }
        }
    }

    private static boolean refersTo(byte[] out, String packagePrefix) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return true;
        }
        for (String r : refs) {
            if (r.startsWith(packagePrefix)) {
                return true;
            }
        }
        return false;
    }

    static boolean warm() {
        ClassCache c = instance;
        return c != null && c.initialSize > 0;
    }

    private static final java.util.regex.Pattern SESSION_NAME = java.util.regex.Pattern.compile("(^(md|fd)[0-9a-f]{6}\\$)|(\\$md\\$[0-9a-f]{6}\\$)|(\\$fd\\$[0-9a-f]{6}\\$)");

    private static boolean hasSessionNames(byte[] out) {
        boolean[] found = new boolean[1];
        new ClassReader(out).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if (SESSION_NAME.matcher(name).find()) {
                    found[0] = true;
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (SESSION_NAME.matcher(name).find()) {
                    found[0] = true;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    private static String generatedReference(byte[] out) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return "unreadable constant pool";
        }
        for (String r : refs) {
            if (r.startsWith("org/spongepowered/asm/synthetic/")) {
                return "Mixin synthetic class";
            }
            if (r.contains("/mixinextras/") && r.contains("/generated/")) {
                if (MixinCacheSupport.localRefType(r) != null) {
                    continue;
                }
                return "MixinExtras generated class";
            }
            int dollar = r.lastIndexOf('$');
            if (dollar > 0 && r.length() - dollar - 1 == 32 && isHex(r, dollar + 1)) {
                return "inner class with a random name";
            }
        }
        return null;
    }

    private static boolean isHex(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) {
                return false;
            }
        }
        return true;
    }

    private long dependencies(byte[] out) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return -1;
        }
        long h = 0x3C6EF372FE94F82BL;
        for (String r : refs) {
            if (r.startsWith("java/") || r.startsWith("javax/") || r.startsWith("jdk/") || r.startsWith("sun/")) {
                continue;
            }
            h = ClassBytes.mix(h, hierarchyHash(r));
        }
        return h == -1 ? -2 : h;
    }

    private long hierarchyHash(String name) {
        Long known = hierarchyHashes.get(name);
        if (known != null) {
            return known;
        }
        long h = ClassBytes.mixStrong(0x243F6A8885A308D3L, name);
        java.util.ArrayDeque<String> work = new java.util.ArrayDeque<>();
        Set<String> seen = new java.util.HashSet<>();
        work.add(name);
        while (!work.isEmpty()) {
            String n = work.poll();
            if (!seen.add(n)) {
                continue;
            }
            for (String s : ClassHierarchy.supertypesOrEmpty(n)) {
                h = ClassBytes.mixStrong(h, s);
                work.add(s);
            }
            h = ClassBytes.mix(h, 0xA5A5A5A5L);
        }
        hierarchyHashes.put(name, h);
        return h;
    }

    private void disable(Throwable t) {
        if (active) {
            active = false;
            LOG.warn("Class cache disabled for this launch", t);
        }
    }

    private String report() {
        StringBuilder sb = new StringBuilder("Class cache\n");
        StartupTimeline.row(sb, "classes taken from the cache", hits.get());
        StartupTimeline.row(sb, "...of them changed by the pipeline", bytesHits.get());
        StartupTimeline.row(sb, "...of them changed by mixins", mixinHits.get());
        StartupTimeline.row(sb, "config plugin records repeated", recordsReplayed.get());
        StartupTimeline.row(sb, "misses: class bytes changed", missInputChanged.get());
        StartupTimeline.row(sb, "misses: kept under another key", missKeyChanged.get());
        StartupTimeline.row(sb, "classes transformed and kept", stored.get());
        StartupTimeline.row(sb, "classes in the cache at start", initialSize);
        if (mixin != null) {
            StartupTimeline.row(sb, "key parts of every mixin target", mixin.commonKeyParts());
        }
        StartupTimeline.row(sb, "cache opened in (ms)", loadNanos / 1_000_000);
        if (verify) {
            StartupTimeline.row(sb, "entries checked (verify)", verifyChecked.get());
        }
        StartupTimeline.row(sb, "time transforming misses (ms)", missNanos.get() / 1_000_000L);
        uncacheable.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(14)
                .forEach(e -> {
                    AtomicLong nanos = uncacheableNanos.get(e.getKey());
                    StartupTimeline.row(sb, "not kept: " + shorten(e.getKey()), e.getValue().get() + " / "
                            + (nanos == null ? 0 : nanos.get() / 1_000_000L) + " ms");
                });
        synchronized (slowest) {
            slowest.stream().sorted(java.util.Comparator.comparingLong(Slow::nanos).reversed())
                    .forEach(s -> StartupTimeline.row(sb, "slow: " + shorten(s.name()), s.nanos() / 1_000_000L + " ms, " + shorten(s.why())));
        }
        return sb.toString();
    }

    private static String shorten(String s) {
        return s.length() <= 38 ? s : "..." + s.substring(s.length() - 35);
    }

    static final class Jasione {
        private static final String PLUGIN = "me.decce.jasione.service.forgelike.LaunchPluginServiceImpl";
        private static final String HOLDERS = "me/decce/jasione/cached/";

        private final Object plugin;
        private final MethodHandle findModule, addReads, gameLoader, classExists, generateFor, defineClass;
        private final Set<String> defined = ConcurrentHashMap.newKeySet();
        private final Set<Module> reading = ConcurrentHashMap.newKeySet();

        private Jasione(Object plugin, MethodHandle findModule, MethodHandle addReads, MethodHandle gameLoader, MethodHandle classExists,
                        MethodHandle generateFor, MethodHandle defineClass) {
            this.plugin = plugin;
            this.findModule = findModule;
            this.addReads = addReads;
            this.gameLoader = gameLoader;
            this.classExists = classExists;
            this.generateFor = generateFor;
            this.defineClass = defineClass;
        }

        static Jasione find(ILaunchPluginService plugin) {
            if (!plugin.getClass().getName().equals(PLUGIN)) {
                return null;
            }
            try {
                MethodHandles.Lookup l = Internals.lookup();
                ClassLoader cl = plugin.getClass().getClassLoader();
                String pkg = "me.decce.jasione.service.transform.";
                Class<?> reflection = Class.forName(pkg + "ReflectionUtil", true, cl);
                Class<?> constants = Class.forName(pkg + "TransformationConstants", true, cl);
                Class<?> generator = Class.forName(pkg + "CacheClassGenerator", true, cl);
                Class<?> core = Class.forName("me.decce.jasione.core.Jasione", true, cl);
                Class<?> configClass = Class.forName("me.decce.jasione.core.JasioneConfig", true, cl);
                Object config = l.findStatic(core, "getConfig", MethodType.methodType(configClass)).invoke();
                if ((boolean) l.findGetter(configClass, "printOptimization", boolean.class).invoke(config)
                        || (boolean) l.findGetter(configClass, "dumpClasses", boolean.class).invoke(config)) {
                    return null;
                }
                String cacheName = (String) l.findStatic(constants, "cacheClassName", MethodType.methodType(String.class, String.class)).invoke("a/B");
                if (!cacheName.equals(HOLDERS + "a/B")) {
                    return null;
                }
                return new Jasione(plugin,
                        l.findVirtual(plugin.getClass(), "findModule", MethodType.methodType(Module.class, String.class)),
                        l.findStatic(reflection, "addReadsAllUnnamed", MethodType.methodType(void.class, Module.class)),
                        l.findStatic(constants, "findClassLoaderForCacheClass", MethodType.methodType(ClassLoader.class)),
                        l.findStatic(reflection, "classExists", MethodType.methodType(boolean.class, ClassLoader.class, String.class)),
                        l.findStatic(generator, "generateFor", MethodType.methodType(byte[].class, String.class, int.class)),
                        l.findStatic(reflection, "defineClass", MethodType.methodType(Class.class, ClassLoader.class, String.class, byte[].class)));
            } catch (Throwable t) {
                LOG.info("Jasione is not the expected shape ({}); classes it changes are not kept", t.toString());
                return null;
            }
        }

        static List<String> enums(byte[] out) {
            List<String> refs = ClassBytes.classReferences(out);
            if (refs == null) {
                return null;
            }
            List<String> enums = new ArrayList<>(2);
            for (String r : refs) {
                if (r.startsWith(HOLDERS)) {
                    enums.add(r.substring(HOLDERS.length()));
                }
            }
            return enums;
        }

        void replay(String className, byte[] out, List<String> enums) throws Throwable {
            ClassLoader loader = null;
            for (String e : enums) {
                if (defined.contains(e)) {
                    continue;
                }
                if (loader == null) {
                    loader = (ClassLoader) gameLoader.invoke();
                }
                String holder = (HOLDERS + e).replace('/', '.');
                if (!(boolean) classExists.invoke(loader, holder)) {
                    int version = (out[4] & 0xFF) << 24 | (out[5] & 0xFF) << 16 | (out[6] & 0xFF) << 8 | out[7] & 0xFF;
                    byte[] bytes = (byte[]) generateFor.invoke(e, version);
                    try {
                        Class<?> ignored = (Class<?>) defineClass.invoke(loader, holder, bytes);
                    } catch (LinkageError alreadyDefined) {
                        // another thread was faster
                    }
                }
                defined.add(e);
            }
            Module module = (Module) findModule.invoke(plugin, className);
            if (module != null && reading.add(module)) {
                addReads.invoke(module);
            }
        }
    }

    static final class Silicium {
        private static final String TRANSFORMER = "dev.denismasterherobrine.silicium.coremod.SiliciumTransformer";
        private final Class<?> transformerClass;
        private final Map<String, Integer> classes;
        private final MethodHandle transformed;
        private final MethodHandle lambdasRewritten;
        final long fingerprint;

        private Silicium(Class<?> transformerClass, Map<String, Integer> classes, MethodHandle transformed, MethodHandle lambdasRewritten, long fingerprint) {
            this.transformerClass = transformerClass;
            this.classes = classes;
            this.transformed = transformed;
            this.lambdasRewritten = lambdasRewritten;
            this.fingerprint = fingerprint;
        }

        static Silicium find(Map<String, List<Object>> transformers) {
            for (List<Object> list : transformers.values()) {
                for (Object t : list) {
                    if (t.getClass().getName().equals(TRANSFORMER)) {
                        try {
                            MethodHandles.Lookup l = Internals.lookup();
                            @SuppressWarnings("unchecked")
                            Map<String, Integer> classes = (Map<String, Integer>) l.findGetter(t.getClass(), "classes", Map.class).invoke(t);
                            Class<?> state = Class.forName("dev.denismasterherobrine.silicium.coremod.CoremodState", false, t.getClass().getClassLoader());
                            MethodHandle transformed = l.findStatic(state, "transformed", MethodType.methodType(void.class, String.class));
                            MethodHandle lambdas = l.findStatic(state, "lambdasRewritten", MethodType.methodType(void.class, int.class));
                            long fp = ClassBytes.mix(Fingerprints.codeSource(t.getClass()), Fingerprints.configFiles("silicium"));
                            return new Silicium(t.getClass(), classes, transformed, lambdas, fp);
                        } catch (Throwable e) {
                            LOG.info("Silicium's coremod is not the expected shape ({}); classes it changes are not kept", e.toString());
                            return null;
                        }
                    }
                }
            }
            return null;
        }

        boolean is(Object transformer) {
            return transformer.getClass() == transformerClass;
        }

        int flags(String internal) {
            Integer f = classes.get(internal);
            return f == null ? 0 : f;
        }

        // These lambdas are hot in shape merging; the JIT cannot inline Silicium's version.
        static final String HOT_LAMBDA_CLASS = "net/minecraft/world/phys/shapes/BooleanOp";

        static byte[] restoreHotLambdas(byte[] out) {
            ClassReader reader = new ClassReader(out);
            org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(reader, 0);
            int[] changed = new int[1];
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                        @Override
                        public void visitInvokeDynamicInsn(String iName, String iDesc, Handle bsm, Object... bsmArgs) {
                            if (bsm.getOwner().equals("dev/denismasterherobrine/silicium/lambda/LazyLambdas") && bsm.getName().equals("metafactory")
                                    && bsm.getDesc().equals(JDK_METAFACTORY.getDesc())) {
                                bsm = JDK_METAFACTORY;
                                changed[0]++;
                            }
                            super.visitInvokeDynamicInsn(iName, iDesc, bsm, bsmArgs);
                        }
                    };
                }
            }, 0);
            return changed[0] == 0 ? out : writer.toByteArray();
        }

        private static final Handle JDK_METAFACTORY = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
                        + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);

        byte[] replayData(byte[] out) {
            int[] counts = new int[2];
            new ClassReader(out).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                            if (opcode == Opcodes.INVOKESTATIC && (owner.equals("dev/denismasterherobrine/silicium/texture/ImageEviction") && mName.equals("pixels")
                                    || owner.equals("dev/denismasterherobrine/silicium/vertex/QuadVertices") && mName.equals("vertices"))) {
                                counts[0]++;
                            }
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String iName, String iDesc, Handle bsm, Object... bsmArgs) {
                            if (bsm.getOwner().equals("dev/denismasterherobrine/silicium/lambda/LazyLambdas")) {
                                counts[1]++;
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            return new byte[] {(byte) (counts[0] > 0 ? 1 : 0), (byte) (counts[1] >>> 24), (byte) (counts[1] >>> 16), (byte) (counts[1] >>> 8), (byte) counts[1]};
        }

        void replay(String internal, byte[] data) throws Throwable {
            if (data == null || data.length < 5) {
                return;
            }
            if (data[0] != 0) {
                transformed.invoke(internal);
            }
            int lambdas = ((data[1] & 0xFF) << 24) | ((data[2] & 0xFF) << 16) | ((data[3] & 0xFF) << 8) | (data[4] & 0xFF);
            if (lambdas > 0) {
                lambdasRewritten.invoke(lambdas);
            }
        }
    }

    static final class Fingerprints {
        private static final Map<Object, Long> CACHE = new ConcurrentHashMap<>();

        private Fingerprints() {}

        private static final Map<String, Long> PACKAGE_MODULES = new java.util.concurrent.ConcurrentHashMap<>();

        static long packageModule(String internalPackage) {
            return PACKAGE_MODULES.computeIfAbsent(internalPackage, pkg -> {
                String dotted = pkg.replace('/', '.');
                try {
                    var manager = cpw.mods.modlauncher.Launcher.INSTANCE.findLayerManager().orElse(null);
                    if (manager == null) {
                        return 0L;
                    }
                    for (var which : cpw.mods.modlauncher.api.IModuleLayerManager.Layer.values()) {
                        var layer = manager.getLayer(which).orElse(null);
                        if (layer == null) {
                            continue;
                        }
                        for (Module m : layer.modules()) {
                            if (m.getPackages().contains(dotted)) {
                                return module(m, dotted);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // unknown
                }
                return 0L;
            });
        }

        private static long module(Module module, String fallbackName) throws Exception {
            var layer = module.getLayer();
            if (layer != null && module.getName() != null) {
                var resolved = layer.configuration().findModule(module.getName());
                if (resolved.isPresent() && resolved.get().reference().location().isPresent()) {
                    var uri = resolved.get().reference().location().get();
                    String nested = nestedJar(uri);
                    if (nested != null) {
                        String version = module.getDescriptor().rawVersion().orElse(null);
                        return ClassBytes.mixStrong(5, module.getName() + "@"
                                + (version != null ? version : nested.substring(nested.lastIndexOf('/') + 1)));
                    }
                    Path p = "file".equals(uri.getScheme()) ? Path.of(uri) : jarOnDisk(uri);
                    if (p == null) {
                        return 0L;
                    }
                    long h = ClassBytes.mixStrong(3, dev.denismasterherobrine.argentum.launch.scan.ScanCache.stablePath(p));
                    if (Files.isRegularFile(p)) {
                        h = ClassBytes.mix(ClassBytes.mix(h, Files.size(p)), dev.denismasterherobrine.argentum.launch.scan.JarStamp.of(p,
                                Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class)));
                    }
                    return h;
                }
            }
            return 0L;
        }

        static long codeSource(Class<?> c) {
            return CACHE.computeIfAbsent(c, k -> {
                try {
                    Path p = null;
                    var module = c.getModule();
                    var layer = module.getLayer();
                    if (layer != null && module.getName() != null) {
                        var resolved = layer.configuration().findModule(module.getName());
                        if (resolved.isPresent() && resolved.get().reference().location().isPresent()) {
                            var uri = resolved.get().reference().location().get();
                            String nested = nestedJar(uri);
                            if (nested != null) {
                                // Nested jar: which copy FML picks varies between launches, so not keyed by location.
                                String version = module.getDescriptor().rawVersion().orElse(null);
                                return ClassBytes.mixStrong(5, module.getName() + "@"
                                        + (version != null ? version : nested.substring(nested.lastIndexOf('/') + 1)));
                            }
                            if ("file".equals(uri.getScheme())) {
                                p = Path.of(uri);
                            } else {
                                p = jarOnDisk(uri);
                                if (p == null) {
                                    return ClassBytes.mixStrong(1, uri.toString());
                                }
                            }
                        }
                    }
                    if (p == null && c.getProtectionDomain().getCodeSource() != null && c.getProtectionDomain().getCodeSource().getLocation() != null) {
                        p = Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI());
                    }
                    if (p == null) {
                        return ClassBytes.mixStrong(2, c.getName());
                    }
                    long h = ClassBytes.mixStrong(3, dev.denismasterherobrine.argentum.launch.scan.ScanCache.stablePath(p));
                    if (Files.isRegularFile(p)) {
                        h = ClassBytes.mix(ClassBytes.mix(h, Files.size(p)), dev.denismasterherobrine.argentum.launch.scan.JarStamp.of(p,
                                Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class)));
                    }
                    return h;
                } catch (Throwable t) {
                    return ClassBytes.mixStrong(4, c.getName());
                }
            });
        }

        private static String nestedJar(java.net.URI uri) {
            if (!"union".equals(uri.getScheme()) || uri.getPath() == null) {
                return null;
            }
            String key = uri.getPath();
            int bang = key.indexOf('!');
            if (bang >= 0) {
                key = key.substring(0, bang);
            }
            key = key.replaceAll("#\\d+", "");
            int inner = key.toLowerCase(java.util.Locale.ROOT).lastIndexOf(".jar/");
            return inner < 0 ? null : key.substring(inner + 5);
        }

        private static Path jarOnDisk(java.net.URI uri) {
            if (!"union".equals(uri.getScheme())) {
                return null;
            }
            String path = uri.getPath();
            if (path == null) {
                return null;
            }
            int hash = path.indexOf('#');
            if (hash >= 0) {
                path = path.substring(0, hash);
            }
            int bang = path.indexOf('!');
            if (bang >= 0) {
                path = path.substring(0, bang);
            }
            if (path.length() > 2 && path.charAt(0) == '/' && path.charAt(2) == ':') {
                path = path.substring(1);
            }
            try {
                Path p = Path.of(path);
                return Files.exists(p) ? p : null;
            } catch (RuntimeException e) {
                return null;
            }
        }

        static long configFiles(String prefix) {
            long h = ClassBytes.mixStrong(5, prefix);
            try {
                Path dir = FMLPaths.CONFIGDIR.get();
                if (dir == null || !Files.isDirectory(dir)) {
                    return h;
                }
                List<Path> files = new ArrayList<>();
                try (var ds = Files.newDirectoryStream(dir, prefix + "*")) {
                    for (Path p : ds) {
                        if (Files.isRegularFile(p)) {
                            files.add(p);
                        }
                    }
                }
                files.sort(null);
                for (Path p : files) {
                    h = ClassBytes.mix(ClassBytes.mixStrong(h, p.getFileName().toString()), ClassBytes.hash(Files.readAllBytes(p)));
                }
            } catch (Throwable ignored) {
                // the jar identity still covers the code
            }
            return h;
        }
    }
}
