package dev.denismasterherobrine.argentum.launch.cache;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.loader.OnModLauncher;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.MixinEnvironment;

public final class ModLauncherClassCache extends ClassCache {
    private enum Rule { PURE, ACCESS_TRANSFORMER, MIXIN, UNCHANGED_ONLY, NEVER_CLAIMS }

    private final Object pluginHandler;
    private final Object transformStore;
    private final Object auditTrail;
    private final MethodHandle computeSet;
    private final MethodHandle needsTransforming;
    private final Map<String, Rule> pluginRules = new HashMap<>();
    private final Map<String, Long> pluginFingerprints = new HashMap<>();
    public static final String FORGE_EVENT = "net/minecraftforge/eventbus/api/Event";
    private static final Map<String, String> UNCHANGED_ONLY_MARKERS = Map.of("jasione", "me/decce/jasione/");
    private final Map<String, List<Object>> transformersByClass;
    private final Silicium silicium;
    private Jasione jasione;
    private final boolean hotLambdaFix = LaunchConfig.get().feature("mod_runtime_fixes");

    private ModLauncherClassCache(ClassCacheStore store, long loadNanos, Object pluginHandler, Object transformStore, Object auditTrail, MethodHandle computeSet,
                       MethodHandle needsTransforming, Map<String, List<Object>> transformersByClass, MixinCacheSupport mixin, Silicium silicium,
                       boolean verify) {
        super(store, loadNanos, mixin, verify);
        this.pluginHandler = pluginHandler;
        this.transformStore = transformStore;
        this.auditTrail = auditTrail;
        this.computeSet = computeSet;
        this.needsTransforming = needsTransforming;
        this.transformersByClass = transformersByClass;
        this.silicium = silicium;
    }

    public static void install(ClassLoader gameLoader) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || installed()) {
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
            MixinCacheSupport mixinSupport = mixinSupport(config);
            Silicium silicium = Silicium.find(transformers);
            Path dir = LoaderBackend.get().gameDir().resolve(".argentum").resolve("classes");
            long env = environmentHash(pluginHandler, lookup, phClass);
            ClassCacheStore cacheStore = ClassCacheStore.open(dir, env, EarlyCache.takeStore());
            ModLauncherClassCache cache = new ModLauncherClassCache(cacheStore, System.nanoTime() - start, pluginHandler, store, audit, computeSet, needs, transformers,
                    mixinSupport, silicium, config.verify);
            cache.configureRules(pluginHandler, lookup, phClass);
            ClassTransformerHook.install(gameLoader, cache::hook);
            cache.started(start);
        } catch (Throwable t) {
            LOG.warn("Class cache unavailable (ModLauncher internals differ); classes are transformed as usual", t);
        }
    }

    private static Map<String, List<Object>> transformersByClass(MethodHandles.Lookup lookup, Object store) throws Throwable {
        ClassLoader cl = store.getClass().getClassLoader();
        Class<?> listClass = Class.forName("cpw.mods.modlauncher.TransformList", false, cl);
        Class<?> labelClass = Class.forName("cpw.mods.modlauncher.TransformTargetLabel", false, cl);
        Map<?, ?> lists = (Map<?, ?>) Internals.getter(store.getClass(), "transformers").invoke(store);
        MethodHandle listMap = Internals.getter(listClass, "transformers");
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
                // Forge's own: they depend on nothing but the class.
                case "capability_token_subclass", "object_holder_definalize", "runtime_enum_extender" -> Rule.PURE;
                // Also on whether a class above it is an event: see plan().
                case "eventbus" -> Rule.PURE;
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
        OnModLauncher loader = (OnModLauncher) LoaderBackend.get();
        h = ClassBytes.mix(h, Fingerprints.codeSource(loader.loaderClass()));
        h = ClassBytes.mix(h, Fingerprints.codeSource(MixinEnvironment.class));
        h = ClassBytes.mix(h, Fingerprints.codeSource(ClassReader.class));
        h = ClassBytes.mixStrong(h, LoaderBackend.get().dedicatedServer() ? "server" : "client");
        h = ClassBytes.mixStrong(h, "mod_runtime_fixes=" + LaunchConfig.get().feature("mod_runtime_fixes"));
        try {
            h = ClassBytes.mixStrong(h, loader.versions());
        } catch (Throwable ignored) {
            // covered by the loader jars above
        }
        Map<?, ?> plugins = (Map<?, ?>) lookup.findGetter(phClass, "plugins", Map.class).invoke(pluginHandler);
        for (Object name : new TreeMap<>(plugins).keySet()) {
            h = ClassBytes.mixStrong(h, (String) name);
            h = ClassBytes.mixStrong(h, plugins.get(name).getClass().getName());
        }
        return mixinProperties(h);
    }

    private Object hook(Object[] args) {
        return transform(args, false);
    }

    // ahead: see Plan.
    private byte[] transform(Object[] args, boolean ahead) {
        byte[] input = (byte[]) args[1];
        String name = (String) args[2];
        String reason = (String) args[3];
        int reasonId = reasonId(reason);
        if (reasonId == 0 && input.length > 0 && !ahead) {
            ClassPreloader.record(name);
        }
        if (!active || input.length == 0 || reasonId < 0) {
            declineOnPreloader(name);
            return null;
        }
        String internal = name.replace('.', '/');
        Type type = Type.getObjectType(internal);
        Plan plan;
        try {
            @SuppressWarnings("unchecked")
            EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>> claims =
                    (EnumMap<ILaunchPluginService.Phase, List<ILaunchPluginService>>) computeSet.invoke(pluginHandler, type, false, reason, auditTrail);
            boolean needs = (boolean) needsTransforming.invoke(transformStore, internal);
            if (claims.isEmpty() && !needs) {
                return input;
            }
            plan = plan(internal, name, reasonId, claims, needs);
            plan.ahead = ahead;
        } catch (ClassPreloader.Declined e) {
            throw e;
        } catch (Throwable t) {
            disable(t);
            declineOnPreloader(name);
            return null;
        }
        return cached(input, name, reason, reasonId, type, plan, () -> original(args, input, name, reason), () -> transform(args, true));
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

    @Override
    protected byte[] adjusted(String internal, int reasonId, byte[] out) {
        return hotLambdas(internal, reasonId) ? fixHotLambdas(out) : out;
    }

    @Override
    protected byte[] ownReplayData(Plan plan, byte[] out) {
        return plan.silicium ? silicium.replayData(out) : null;
    }

    @Override
    protected List<String> holders(Plan plan, byte[] out) {
        return plan.jasione ? Jasione.enums(out) : List.of();
    }

    @Override
    protected boolean replayOwn(Plan plan, Type type, byte[] out, Extra extra, boolean changed) throws Throwable {
        if (plan.silicium && changed) {
            silicium.replay(type.getInternalName(), extra.silicium());
        }
        if (!extra.enums().isEmpty()) {
            if (!plan.jasione) {
                return false;
            }
            jasione.replay(type.getClassName(), out, extra.enums());
        }
        return true;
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
                if (rule == Rule.MIXIN && (LoaderBackend.get().mixinUntargeted(dotted)
                        || reasonId == COMPUTING_FRAMES && LoaderBackend.get().mixinLeavesFrameReads())) {
                    continue;
                }
                key = ClassBytes.mixStrong(ClassBytes.mix(key, e.getKey().ordinal()), pluginName);
                if (pluginName.equals("eventbus")) {
                    if (!ScanIndexer.complete()) {
                        plan.why = "event bus (scan index not complete)";
                        return plan;
                    }
                    key = ClassBytes.mix(key, ClassHierarchy.mayExtend(internal, FORGE_EVENT) ? 1 : 2);
                }
                switch (rule) {
                    case ACCESS_TRANSFORMER -> {
                        long fp = ((OnModLauncher) LoaderBackend.get()).accessTransformers(internal);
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
                } else if (cls.startsWith("net.neoforged.coremod.transformer.CoreMod") || cls.startsWith("net.minecraftforge.coremod.transformer.CoreMod")) {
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
        return withMixins(plan, internal, dotted, key);
    }
}
