package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.gate.MixinWrappers;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ClassIndex;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;

public final class MixinCacheSupport {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    private static final String MIXIN_MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
    private static final Set<String> KNOWN_EXTENSIONS = Set.of(
            "org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionCheckClass",
            "org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionCheckInterfaces",
            "org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionClassExporter",
            "org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionLVTCleaner");
    private static final Set<String> KNOWN_MIXINEXTRAS_EXTENSIONS = Set.of("LateInjectionApplicatorExtension",
            "WrapMethodApplicatorExtension", "ServiceInitializationExtension", "SugarPostProcessingExtension", "MixinTransformerExtension");
    private static final Set<String> KNOWN_MIXINSQUARED_EXTENSIONS = Set.of("ExtensionCancelApplication", "ExtensionAnnotationAdjust");
    private static final Map<String, java.util.function.Predicate<String>> SILICIUM_EXTENSIONS = Map.of(
            "LazyFieldExtension", c -> false,
            "PixelAccessExtension", c -> false,
            "VertexAccessExtension", c -> c.equals("net/minecraft/client/renderer/block/model/BakedQuad"),
            "QuadStateCheckExtension", c -> c.equals("net/minecraft/client/renderer/block/model/BakedQuad"),
            "BakeryAccessExtension", c -> c.equals("net/minecraft/client/resources/model/ModelBakery"),
            "OwoStackExtension", c -> c.equals("net/minecraft/world/item/ItemStack"),
            "TaczSoundExtension", c -> c.startsWith("com/tacz/guns/client/"),
            "KubeJsServerExtension", c -> c.equals("dev/latvian/mods/kubejs/web/KJSHTTPServer"),
            "GeckoKeyframeExtension", c -> c.startsWith("software/bernie/geckolib/") && c.endsWith("/Keyframe"),
            "AzureKeyframeExtension", c -> c.startsWith("mod/azure/azurelib") && (c.endsWith("/Keyframe") || c.endsWith("/AzKeyframe")));
    // Extensions that only look at mixins into the classes of their own mod.
    private static final Map<String, java.util.function.Predicate<String>> OWN_CLASSES_EXTENSIONS = Map.of(
            "org.embeddedt.embeddium_integrity.MixinTaintDetector", c -> c.startsWith("me/jellysquid/mods/sodium") || c.startsWith("org/embeddedt/embeddium"));
    private static final String FABRIC_ASM_EXTENSION = "com.chocohead.mm.Extension";
    private static final Set<String> OWN_PLUGIN_QUEUE_EXTENSIONS = Set.of(
            "dev.denismasterherobrine.generatoraccelerator2.compat.LateInspection");
    private volatile List<java.util.function.Predicate<String>> extensionExcludes = List.of();
    private volatile List<IExtension> observers = List.of();
    private volatile long extensionKey;
    private volatile boolean constraintsActive;
    private volatile long modListKey;

    private long modListKey() {
        long k = modListKey;
        if (k == 0) {
            TreeSet<String> mods = new TreeSet<>();
            for (var mod : LoaderBackend.get().mods()) {
                mods.add(mod.id() + '@' + mod.version());
            }
            k = 0x3C6EF372FE94F82BL;
            for (String mod : mods) {
                k = ClassBytes.mixStrong(k, mod);
            }
            modListKey = k == 0 ? 1 : k;
        }
        return modListKey;
    }
    private volatile MethodHandle cancellerShouldCancel;
    private volatile Set<?> adjusters;
    private volatile long adjusterKey;
    private final MethodHandle mixinTargetClasses;

    private final MethodHandle processorGetter, configsGetter, pendingGetter, extensionsGetter, activeExtensionsGetter, mixinClassName, mixinPriority, mixinParent, mixinPlugin, mixinInfoClassInfo, pluginInstance, configName,
            configPostApply, classInfoForName, classInfoAddMethod, classInfoAddInterface, classInfoAddApplied, mixinMapping, nestHostCoprocessor,
            nestHostMembers, couldTransformClass, classInfoMethods, classInfoFindMethod, methodOriginalName, methodOriginalDesc, methodName,
            methodIsRenamed, methodIsConformed, methodConform, lockGetter, lockDepth, lockPop, hasPendingMixinsFor;
    private final int includeAllMembers;
    private final Class<?> transformerClass;
    private final Map<Class<?>, Boolean> pluginEmpty = new ConcurrentHashMap<>();
    private volatile Boolean extensionsKnown;
    private volatile String blockingExtension;
    private volatile boolean settled;

    MixinCacheSupport() throws Throwable {
        MethodHandles.Lookup l = Internals.lookup();
        ClassLoader cl = MixinEnvironment.class.getClassLoader();
        Class<?> transformer = Class.forName("org.spongepowered.asm.mixin.transformer.MixinTransformer", false, cl);
        Class<?> processor = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor", false, cl);
        Class<?> config = Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig", false, cl);
        Class<?> info = Class.forName("org.spongepowered.asm.mixin.transformer.MixinInfo", false, cl);
        Class<?> pluginHandle = Class.forName("org.spongepowered.asm.mixin.transformer.PluginHandle", false, cl);
        Class<?> classInfo = Class.forName("org.spongepowered.asm.mixin.transformer.ClassInfo", false, cl);
        Class<?> extensions = Class.forName("org.spongepowered.asm.mixin.transformer.ext.Extensions", false, cl);
        Class<?> configPlugin = Class.forName("org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin", false, cl);
        this.transformerClass = transformer;
        Class<?> nestHost = Class.forName("org.spongepowered.asm.mixin.transformer.MixinCoprocessorNestHost", false, cl);
        Class<?> classInfoMethod = Class.forName("org.spongepowered.asm.mixin.transformer.ClassInfo$Method", false, cl);
        mixinMapping = l.findGetter(config, "mixinMapping", Map.class);
        nestHostCoprocessor = l.findGetter(transformer, "nestHostCoprocessor", nestHost);
        nestHostMembers = l.findGetter(nestHost, "nestHosts", Map.class);
        MethodHandle could = null;
        try {
            could = l.findVirtual(processor, "couldTransformClass", MethodType.methodType(boolean.class, MixinEnvironment.class, String.class));
        } catch (NoSuchMethodException e) {
            // Not in every version: classes loaded while Mixin prepares are not kept then.
        }
        couldTransformClass = could;
        classInfoMethods = l.findVirtual(classInfo, "getMethods", MethodType.methodType(Set.class));
        classInfoFindMethod = l.findVirtual(classInfo, "findMethod", MethodType.methodType(classInfoMethod, String.class, String.class, int.class));
        methodOriginalName = l.findVirtual(classInfoMethod, "getOriginalName", MethodType.methodType(String.class));
        methodOriginalDesc = l.findVirtual(classInfoMethod, "getOriginalDesc", MethodType.methodType(String.class));
        methodName = l.findVirtual(classInfoMethod, "getName", MethodType.methodType(String.class));
        methodIsRenamed = l.findVirtual(classInfoMethod, "isRenamed", MethodType.methodType(boolean.class));
        methodIsConformed = l.findVirtual(classInfoMethod, "isConformed", MethodType.methodType(boolean.class));
        methodConform = l.findVirtual(classInfoMethod, "conform", MethodType.methodType(String.class, String.class));
        includeAllMembers = (int) l.findStaticGetter(classInfo, "INCLUDE_ALL", int.class).invoke();
        Class<?> reEntranceLock = Class.forName("org.spongepowered.asm.util.ReEntranceLock", false, cl);
        lockGetter = l.findGetter(processor, "lock", reEntranceLock);
        lockDepth = l.findVirtual(reEntranceLock, "getDepth", MethodType.methodType(int.class));
        lockPop = l.findVirtual(reEntranceLock, "pop", MethodType.methodType(reEntranceLock));
        hasPendingMixinsFor = l.findVirtual(config, "hasPendingMixinsFor", MethodType.methodType(boolean.class, String.class));
        processorGetter = l.findGetter(transformer, "processor", processor);
        configsGetter = l.findGetter(processor, "configs", List.class);
        pendingGetter = l.findGetter(processor, "pendingConfigs", List.class);
        extensionsGetter = l.findGetter(processor, "extensions", extensions);
        activeExtensionsGetter = l.findGetter(extensions, "activeExtensions", List.class);
        mixinClassName = l.findVirtual(info, "getClassName", MethodType.methodType(String.class));
        mixinPriority = l.findVirtual(info, "getPriority", MethodType.methodType(int.class));
        mixinParent = l.findVirtual(info, "getParent", MethodType.methodType(config));
        mixinPlugin = l.findGetter(info, "plugin", pluginHandle);
        mixinTargetClasses = l.findVirtual(info, "getTargetClasses", MethodType.methodType(List.class));
        mixinInfoClassInfo = l.findGetter(info, "info", classInfo);
        pluginInstance = l.findGetter(pluginHandle, "plugin", configPlugin);
        configName = l.findVirtual(config, "getName", MethodType.methodType(String.class));
        configPostApply = l.findVirtual(config, "postApply", MethodType.methodType(void.class, String.class, ClassNode.class));
        classInfoForName = l.findStatic(classInfo, "forName", MethodType.methodType(classInfo, String.class));
        classInfoAddMethod = l.findVirtual(classInfo, "addMethod", MethodType.methodType(void.class, MethodNode.class));
        classInfoAddInterface = l.findVirtual(classInfo, "addInterface", MethodType.methodType(void.class, String.class));
        classInfoAddApplied = l.findVirtual(classInfo, "addAppliedMixin", MethodType.methodType(void.class, info));
    }

    private volatile MethodHandle transformedCountGetter;

    int transformedCount() {
        try {
            Object p = processor();
            if (p == null) {
                return 0;
            }
            MethodHandle g = transformedCountGetter;
            if (g == null) {
                g = Internals.lookup().findGetter(p.getClass(), "transformedCount", int.class);
                transformedCountGetter = g;
            }
            return (int) g.invoke(p);
        } catch (Throwable t) {
            return 0;
        }
    }

    private Object processor() throws Throwable {
        Object t = MixinWrappers.unwrapped(MixinEnvironment.getCurrentEnvironment().getActiveTransformer());
        if (t == null || t.getClass() != transformerClass) {
            return null;
        }
        return processorGetter.invoke(t);
    }

    boolean settled() {
        if (settled) {
            return Mixins.getUnvisitedCount() == 0;
        }
        try {
            if (MixinEnvironment.getCurrentEnvironment().getPhase() != MixinEnvironment.Phase.DEFAULT || Mixins.getUnvisitedCount() > 0) {
                return false;
            }
            Object p = processor();
            if (p == null) {
                return false;
            }
            List<?> configs = (List<?>) configsGetter.invoke(p);
            List<?> pending = (List<?>) pendingGetter.invoke(p);
            if (configs == null || configs.isEmpty() || (pending != null && !pending.isEmpty())) {
                return false;
            }
            settled = true;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    boolean extensionsKnown() {
        Boolean known = extensionsKnown;
        if (known != null) {
            if (!known || activeCount == activeExtensionCount()) {
                return known;
            }
        }
        try {
            Object p = processor();
            if (p == null) {
                return false;
            }
            activeCount = activeExtensionCount();
            Object transformer = LoaderBackend.get().mixinTransformer();
            Set<String> wrapperTargets = MixinWrappers.interfaces(transformer);
            if (wrapperTargets == null) {
                blockingExtension = "wrapped transformer " + transformer.getClass().getName();
                extensionsKnown = false;
                LOG.info("Class cache keeps no classes that mixins change: Mixin's transformer is wrapped by {}", transformer.getClass().getName());
                return false;
            }
            List<?> active = (List<?>) activeExtensionsGetter.invoke(extensionsGetter.invoke(p));
            List<String> unknown = new ArrayList<>();
            List<java.util.function.Predicate<String>> excludes = new ArrayList<>();
            List<String> names = new ArrayList<>();
            List<IExtension> looking = new ArrayList<>();
            boolean constraints = false;
            for (Object ext : active) {
                Class<?> type = ext.getClass();
                String name = type.getName();
                String simple = type.getSimpleName();
                boolean mixinExtras = name.contains("mixinextras") && KNOWN_MIXINEXTRAS_EXTENSIONS.contains(simple);
                boolean mixinSquared = name.contains("mixinsquared") && KNOWN_MIXINSQUARED_EXTENSIONS.contains(simple) && mixinSquared(type);
                boolean isConstraints = name.contains("mixinconstraints") && simple.equals("ConstraintsMixinExtension");
                boolean silicium = name.startsWith("dev.denismasterherobrine.silicium.") && SILICIUM_EXTENSIONS.containsKey(simple)
                        && siliciumVersionKnown();
                java.util.function.Predicate<String> classOnly = classOnly(ext);
                if (classOnly != null) {
                    excludes.add(classOnly.negate());
                    names.add(name + "@" + extensionIdentity(type, name));
                    continue;
                }
                java.util.function.Predicate<String> replaced = name.equals(FABRIC_ASM_EXTENSION) ? replacedByFabricAsm(ext, type) : null;
                if (replaced != null) {
                    excludes.add(replaced);
                    names.add(name + "@" + extensionIdentity(type, name));
                    continue;
                }
                if (!KNOWN_EXTENSIONS.contains(name) && !mixinExtras && !mixinSquared && !isConstraints && !silicium && !OWN_CLASSES_EXTENSIONS.containsKey(name)
                        && !OWN_PLUGIN_QUEUE_EXTENSIONS.contains(name)) {
                    if (ext instanceof IExtension extension && onlyLooks(type)) {
                        looking.add(extension);
                        names.add(name + "@" + extensionIdentity(type, name));
                    } else {
                        unknown.add(name);
                    }
                    continue;
                }
                constraints |= isConstraints;
                if (silicium) {
                    excludes.add(SILICIUM_EXTENSIONS.get(simple));
                }
                if (OWN_CLASSES_EXTENSIONS.containsKey(name)) {
                    excludes.add(OWN_CLASSES_EXTENSIONS.get(name));
                }
                names.add(name.startsWith("org.spongepowered.") ? name : name + "@" + extensionIdentity(type, name));
            }
            // Sorted: registration order varies between launches.
            names.sort(null);
            if (!unknown.isEmpty()) {
                blockingExtension = unknown.get(0);
                extensionsKnown = false;
                LOG.info("Class cache keeps no classes that mixins change: Mixin extension(s) {} may record something per class", unknown);
                return false;
            }
            long k = 0x2545F4914F6CDD1DL;
            for (String n : names) {
                k = ClassBytes.mixStrong(k, n);
            }
            constraintsActive = constraints;
            extensionKey = k == 0 ? 1 : k;
            LOG.debug("Class cache: Mixin extensions keyed {} -> {}", names, Long.toHexString(extensionKey));
            if (!wrapperTargets.isEmpty()) {
                excludes.add(c -> ClassHierarchy.mayImplement(c, wrapperTargets));
            }
            if (!looking.isEmpty()) {
                LOG.debug("Class cache: Mixin extensions {} only look at finished classes; they are shown those from the cache as well", looking);
            }
            observers = List.copyOf(looking);
            extensionExcludes = List.copyOf(excludes);
            extensionsKnown = true;
            return true;
        } catch (Throwable t) {
            LOG.info("Class cache keeps no classes that mixins change: Mixin's extensions could not be inspected ({})", t.toString());
            extensionsKnown = false;
            return false;
        }
    }

    // An extension that says so itself, for each class: does it do nothing but change that class, from the class and its mixins alone? Null if it cannot be asked.
    private static java.util.function.Predicate<String> classOnly(Object extension) {
        MethodHandle ask = classOnly(extension, String.class);
        return ask == null ? null : name -> {
            try {
                return (boolean) ask.invoke(name);
            } catch (Throwable t) {
                return false;
            }
        };
    }

    private static MethodHandle classOnly(Object owner, Class<?>... asked) {
        try {
            java.lang.reflect.Method m = owner.getClass().getMethod("argentumClassOnly", asked);
            return m.getReturnType() != boolean.class || java.lang.reflect.Modifier.isStatic(m.getModifiers()) ? null : Internals.lookup().unreflect(m).bindTo(owner);
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Throwable t) {
            LOG.info("Class cache: {} could not be asked which classes it only changes ({})", owner.getClass().getName(), t.toString());
            return null;
        }
    }

    // Whether an extension does nothing before and after mixins are applied: then all it gets is the finished class.
    private static boolean onlyLooks(Class<?> extension) {
        if (extension.getSuperclass() != Object.class) {
            return false;
        }
        String file = extension.getName().substring(extension.getName().lastIndexOf('.') + 1) + ".class";
        try (InputStream in = extension.getResourceAsStream(file)) {
            if (in == null) {
                return false;
            }
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            int empty = 0;
            for (MethodNode m : node.methods) {
                if ((m.name.equals("preApply") || m.name.equals("postApply")) && m.desc.equals("(Lorg/spongepowered/asm/mixin/transformer/ext/ITargetClassContext;)V")) {
                    for (AbstractInsnNode insn : m.instructions) {
                        if (insn.getOpcode() >= 0 && insn.getOpcode() != Opcodes.RETURN) {
                            return false;
                        }
                    }
                    empty++;
                }
            }
            return empty == 2;
        } catch (Exception e) {
            return false;
        }
    }

    String blockingExtension() {
        return blockingExtension;
    }

    private static long extensionIdentity(Class<?> type, String name) {
        if (name.contains("mixinsquared") || name.contains("mixinextras") || name.contains("mixinconstraints")) {
            String resource = "/" + name.replace('.', '/') + ".class";
            try (InputStream in = type.getResourceAsStream(resource)) {
                if (in != null) {
                    return ClassBytes.hash(in.readAllBytes());
                }
            } catch (Exception ignored) {
                // fall back to the jar
            }
        }
        return Fingerprints.codeSource(type);
    }

    private volatile int activeCount = -1;

    private int activeExtensionCount() {
        try {
            Object p = processor();
            return p == null ? -1 : ((List<?>) activeExtensionsGetter.invoke(extensionsGetter.invoke(p))).size();
        } catch (Throwable t) {
            return -1;
        }
    }

    long extensionKey() {
        return extensionKey;
    }

    private static final String LOCAL_REF_PACKAGE = "/sugar/impl/ref/generated/";

    static org.objectweb.asm.Type localRefType(String internalName) {
        int at = internalName.indexOf(LOCAL_REF_PACKAGE);
        if (at < 0 || !internalName.contains("mixinextras")) {
            return null;
        }
        return switch (internalName.substring(at + LOCAL_REF_PACKAGE.length())) {
            case "LocalBooleanRefImpl" -> org.objectweb.asm.Type.BOOLEAN_TYPE;
            case "LocalByteRefImpl" -> org.objectweb.asm.Type.BYTE_TYPE;
            case "LocalCharRefImpl" -> org.objectweb.asm.Type.CHAR_TYPE;
            case "LocalShortRefImpl" -> org.objectweb.asm.Type.SHORT_TYPE;
            case "LocalIntRefImpl" -> org.objectweb.asm.Type.INT_TYPE;
            case "LocalLongRefImpl" -> org.objectweb.asm.Type.LONG_TYPE;
            case "LocalFloatRefImpl" -> org.objectweb.asm.Type.FLOAT_TYPE;
            case "LocalDoubleRefImpl" -> org.objectweb.asm.Type.DOUBLE_TYPE;
            case "LocalRefImpl" -> org.objectweb.asm.Type.getType(Object.class);
            default -> null;
        };
    }

    private final Map<String, MethodHandle> localRefGenerators = new ConcurrentHashMap<>();
    private final Set<String> localRefsReady = ConcurrentHashMap.newKeySet();
    private static final MethodHandle NO_GENERATOR = MethodHandles.constant(Object.class, null);

    boolean ensureLocalRefs(byte[] classBytes) throws Throwable {
        List<String> refs = ClassBytes.classReferences(classBytes);
        if (refs == null) {
            return false;
        }
        for (String r : refs) {
            org.objectweb.asm.Type type = localRefType(r);
            if (type == null || localRefsReady.contains(r)) {
                continue;
            }
            String prefix = r.substring(0, r.indexOf(LOCAL_REF_PACKAGE));
            MethodHandle generator = once(localRefGenerators, prefix, MixinCacheSupport::findLocalRefGenerator);
            if (generator == NO_GENERATOR) {
                return false;
            }
            Object p = processor();
            if (p == null) {
                return false;
            }
            String name;
            synchronized (p) {
                if (!mixinExtrasReady(prefix)) {
                    return false;
                }
                try {
                    name = (String) generator.invoke(type);
                } catch (Throwable t) {
                    forget(prefix, r);
                    LOG.warn("MixinExtras could not make {}; the class that uses it is transformed as usual", r, t);
                    return false;
                }
            }
            if (name == null || !name.replace('.', '/').equals(r)) {
                return false;
            }
            localRefsReady.add(r);
        }
        return true;
    }

    private static MethodHandle findLocalRefGenerator(String prefix) {
        Class<?> generator = mixinExtrasClass(prefix, ".sugar.impl.ref.LocalRefClassGenerator");
        if (generator != null) {
            try {
                return Internals.lookup().findStatic(generator, "getForType",
                        MethodType.methodType(String.class, org.objectweb.asm.Type.class));
            } catch (Throwable ignored) {
                // another version: not known
            }
        }
        return NO_GENERATOR;
    }

    private static Class<?> mixinExtrasClass(String prefix, String name) {
        for (ClassLoader cl : new ClassLoader[] {MixinEnvironment.class.getClassLoader(), Thread.currentThread().getContextClassLoader(),
                MixinCacheSupport.class.getClassLoader()}) {
            if (cl == null) {
                continue;
            }
            try {
                return Class.forName(prefix.replace('/', '.') + name, true, cl);
            } catch (Throwable ignored) {
                // try the next loader
            }
        }
        return null;
    }

    private final Map<String, MethodHandle> mixinExtrasServices = new ConcurrentHashMap<>();

    private boolean mixinExtrasReady(String prefix) {
        MethodHandle getInstance = once(mixinExtrasServices, prefix, MixinCacheSupport::findMixinExtrasService);
        if (getInstance == NO_GENERATOR) {
            return true;
        }
        try {
            Object service = getInstance.invoke();
            return service != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static MethodHandle findMixinExtrasService(String prefix) {
        Class<?> service = mixinExtrasClass(prefix, ".service.MixinExtrasService");
        if (service != null) {
            for (java.lang.reflect.Method m : service.getDeclaredMethods()) {
                if (m.getName().equals("getInstance") && m.getParameterCount() == 0 && java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    try {
                        return Internals.lookup().unreflect(m);
                    } catch (IllegalAccessException ignored) {
                        // as if there were none
                    }
                }
            }
        }
        return NO_GENERATOR;
    }

    private static void forget(String prefix, String internalName) {
        try {
            Class<?> generator = mixinExtrasClass(prefix, ".sugar.impl.ref.LocalRefClassGenerator");
            if (generator == null) {
                return;
            }
            for (java.lang.reflect.Field f : generator.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                    Map<?, ?> names = (Map<?, ?>) Internals.lookup().unreflectGetter(f).invoke();
                    names.values().removeIf(n -> internalName.equals(String.valueOf(n).replace('.', '/')));
                }
            }
        } catch (Throwable t) {
            LOG.debug("MixinExtras' note of {} could not be taken back", internalName, t);
        }
    }

    // Fabric-ASM changes the classes in its table, which mods may still add to; of all others only what follows from the class itself.
    private static java.util.function.Predicate<String> replacedByFabricAsm(Object extension, Class<?> type) {
        try {
            for (java.lang.reflect.Field f : type.getDeclaredFields()) {
                if (!f.getName().equals("mixinPackage") && !f.getName().equals("classReplacers")) {
                    return null;
                }
            }
            Map<?, ?> table = (Map<?, ?>) Internals.getField(extension, type, "classReplacers", Map.class);
            return table == null ? null : table::containsKey;
        } catch (Throwable t) {
            LOG.debug("Fabric-ASM's extension is another than the known one", t);
            return null;
        }
    }

    boolean extensionExcludes(String internalName) {
        for (java.util.function.Predicate<String> p : extensionExcludes) {
            if (p.test(internalName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean siliciumVersionKnown() {
        try {
            String version = LoaderBackend.get().modVersion("silicium");
            return version != null && version.startsWith("1.3.");
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean mixinSquared(Class<?> extension) {
        try {
            String name = extension.getName();
            String root = name.substring(0, name.lastIndexOf('.', name.lastIndexOf('.') - 1));
            ClassLoader cl = extension.getClassLoader();
            MethodHandles.Lookup l = Internals.lookup();
            if (extension.getSimpleName().equals("ExtensionCancelApplication")) {
                Class<?> registrar = Class.forName(root + ".canceller.MixinCancellerRegistrar", false, cl);
                MethodHandle shouldCancel;
                try {
                    shouldCancel = l.findStatic(registrar, "shouldCancel",
                            MethodType.methodType(boolean.class, List.class, String.class, java.util.function.Consumer.class));
                } catch (NoSuchMethodException e) {
                    // MixinSquared 0.1 does not say who cancels.
                    shouldCancel = MethodHandles.dropArguments(
                            l.findStatic(registrar, "shouldCancel", MethodType.methodType(boolean.class, List.class, String.class)), 2, java.util.function.Consumer.class);
                }
                cancellerShouldCancel = shouldCancel;
            } else {
                Class<?> registrar = Class.forName(root + ".adjuster.MixinAnnotationAdjusterRegistrar", false, cl);
                adjusters = (Set<?>) l.findStaticGetter(registrar, "adjusters", Set.class).invoke();
            }
            return true;
        } catch (Throwable t) {
            LOG.info("MixinSquared's registries not found next to {} ({})", extension.getName(), t.toString());
            return false;
        }
    }

    private long adjusterKey() {
        Set<?> registered = adjusters;
        if (registered == null || registered.isEmpty()) {
            return 0;
        }
        long k = adjusterKey;
        if (k == 0) {
            k = ClassIndex.allJarsFingerprint();
            // Sorted: iteration order varies between launches.
            TreeSet<String> adjusterClasses = new TreeSet<>();
            for (Object a : List.copyOf(registered)) {
                adjusterClasses.add(a.getClass().getName() + "@" + Fingerprints.codeSource(a.getClass()));
            }
            for (String a : adjusterClasses) {
                k = ClassBytes.mixStrong(k, a);
            }
            adjusterKey = k == 0 ? 1 : k;
        }
        return k;
    }

    String commonKeyParts() {
        return String.format(java.util.Locale.ROOT, "adjusters %08x (%d), jars %08x, extensions %08x, mods %08x", (int) adjusterKey,
                adjusters == null ? 0 : adjusters.size(), (int) ClassIndex.allJarsFingerprint(), (int) extensionKey, (int) modListKey);
    }

    private record Targets(int configs, Map<String, List<Object>> mixins, Set<String> nestHosts) {}

    private volatile Targets targets;
    private final Map<String, Long> supertypeKeys = new ConcurrentHashMap<>();

    private Targets targets() throws Throwable {
        Object transformer = MixinWrappers.unwrapped(MixinEnvironment.getCurrentEnvironment().getActiveTransformer());
        if (transformer == null || transformer.getClass() != transformerClass) {
            return null;
        }
        List<?> configs = (List<?>) configsGetter.invoke(processorGetter.invoke(transformer));
        Targets t = targets;
        if (t != null && t.configs() == configs.size()) {
            return t;
        }
        synchronized (this) {
            t = targets;
            if (t != null && t.configs() == configs.size()) {
                return t;
            }
            List<?> copy = List.copyOf(configs);
            Map<String, TreeSet<Object>> sorted = new java.util.HashMap<>(8192);
            for (Object config : copy) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) mixinMapping.invoke(config)).entrySet()) {
                    List<?> mixins = (List<?>) e.getValue();
                    if (!mixins.isEmpty()) {
                        sorted.computeIfAbsent((String) e.getKey(), k -> new TreeSet<>()).addAll(mixins);
                    }
                }
            }
            Map<String, List<Object>> mixins = new java.util.HashMap<>(sorted.size() * 2);
            sorted.forEach((target, set) -> mixins.put(target, List.copyOf(set)));
            @SuppressWarnings("unchecked")
            Map<String, ?> hosts = (Map<String, ?>) nestHostMembers.invoke(nestHostCoprocessor.invoke(transformer));
            supertypeKeys.clear();
            t = new Targets(copy.size(), mixins, Set.copyOf(hosts.keySet()));
            targets = t;
            return t;
        }
    }

    boolean nestHost(String dotted) throws Throwable {
        Targets t = targets();
        return t == null || t.nestHosts().contains(dotted);
    }

    List<Object> mixinsFor(String dottedName) throws Throwable {
        Targets t = targets();
        return t == null ? null : t.mixins().getOrDefault(dottedName, List.of());
    }

    boolean passesUntouched(String dotted) {
        if (couldTransformClass == null) {
            return false;
        }
        Object lock = null;
        int depth = 0;
        try {
            Object p = processor();
            if (p == null) {
                return false;
            }
            lock = lockGetter.invoke(p);
            depth = (int) lockDepth.invoke(lock);
            if (depth == 0) {
                // Asking here would make Mixin select and prepare its configs.
                return false;
            }
            for (Object config : List.copyOf((List<?>) pendingGetter.invoke(p))) {
                if ((boolean) hasPendingMixinsFor.invoke(config, dotted)) {
                    // Asking would make Mixin throw without releasing its lock.
                    return false;
                }
            }
            return !(boolean) couldTransformClass.invoke(p, MixinEnvironment.getCurrentEnvironment(), dotted);
        } catch (Throwable t) {
            giveBack(lock, depth);
            return false;
        }
    }

    private void giveBack(Object lock, int depth) {
        try {
            while (lock != null && (int) lockDepth.invoke(lock) > depth) {
                Object ignored = lockPop.invoke(lock);
            }
        } catch (Throwable t) {
            LOG.warn("Mixin's re-entrance lock could not be brought back to depth {}", depth, t);
        }
    }

    record Rename(String mixin, String name, String desc, String newName) {}

    List<Rename> renames(List<Object> mixins, java.util.regex.Pattern sessionName) throws Throwable {
        List<Rename> out = new ArrayList<>();
        Object p = processor();
        if (p == null) {
            return out;
        }
        synchronized (p) {
            for (Object m : mixins) {
                Object info = mixinInfoClassInfo.invoke(m);
                if (info == null) {
                    continue;
                }
                for (Object method : (Set<?>) classInfoMethods.invoke(info)) {
                    if ((boolean) methodIsRenamed.invoke(method)) {
                        String name = (String) methodName.invoke(method);
                        if (sessionName.matcher(name).find()) {
                            out.add(new Rename((String) mixinClassName.invoke(m), (String) methodOriginalName.invoke(method),
                                    (String) methodOriginalDesc.invoke(method), name));
                        }
                    }
                }
            }
        }
        return out;
    }

    private boolean conform(List<Object> mixins, List<Rename> renames) throws Throwable {
        Object[] methods = new Object[renames.size()];
        for (int i = 0; i < methods.length; i++) {
            Rename r = renames.get(i);
            Object info = null;
            for (Object m : mixins) {
                if (r.mixin().equals(mixinClassName.invoke(m))) {
                    info = mixinInfoClassInfo.invoke(m);
                }
            }
            Object method = info == null ? null : classInfoFindMethod.invoke(info, r.name(), r.desc(), includeAllMembers);
            if (method == null || (boolean) methodIsConformed.invoke(method) && !r.newName().equals(methodName.invoke(method))) {
                return false;
            }
            methods[i] = method;
        }
        for (int i = 0; i < methods.length; i++) {
            if (!(boolean) methodIsConformed.invoke(methods[i])) {
                String ignored = (String) methodConform.invoke(methods[i], renames.get(i).newName());
            }
        }
        return true;
    }

    static final ThreadLocal<String> ZERO_REASON = new ThreadLocal<>();

    private static final String KEY_DEBUG = System.getProperty("argentum.cacheKeyDebug");

    long key(String internalName, List<Object> mixins) throws Throwable {
        long h = keyOf(mixins, internalName);
        if (h == 0) {
            return 0;
        }
        if (internalName.equals(KEY_DEBUG)) {
            StringBuilder sb = new StringBuilder();
            for (Object m : mixins) {
                String name = (String) mixinClassName.invoke(m);
                String internal = name.replace('.', '/');
                int slash = internal.lastIndexOf('/');
                sb.append("\n  mixin ").append(name).append(" prio ").append((int) mixinPriority.invoke(m))
                        .append(" config ").append((String) configName.invoke(mixinParent.invoke(m)))
                        .append(" jar ").append(Long.toHexString(slash < 0 ? 0 : ClassIndex.packageJar(internal.substring(0, slash))));
            }
            LOG.info("Class cache key parts of {}: own {} adjusters {} extensions {} constraints {} allJars {}{}", internalName,
                    Long.toHexString(h), Long.toHexString(adjusterKey()), Long.toHexString(extensionKey), constraintsActive,
                    Long.toHexString(constraintsActive ? modListKey() : 0), sb);
        }
        h = ClassBytes.mix(h, adjusterKey());
        h = ClassBytes.mix(h, extensionKey);
        if (constraintsActive) {
            h = ClassBytes.mix(h, modListKey());
        }
        Set<String> seen = new HashSet<>();
        List<String> work = new ArrayList<>();
        for (String s : ClassHierarchy.supertypesOrEmpty(internalName)) {
            work.add(s);
        }
        while (!work.isEmpty()) {
            String s = work.remove(work.size() - 1);
            if (!seen.add(s) || s.startsWith("java/")) {
                continue;
            }
            List<Object> superMixins = mixinsFor(s.replace('/', '.'));
            if (superMixins != null && !superMixins.isEmpty()) {
                Long known = supertypeKeys.get(s);
                long sk = known != null ? known : keyOf(superMixins, null);
                if (sk == 0) {
                    return 0;
                }
                if (known == null) {
                    supertypeKeys.put(s, sk);
                }
                if (internalName.equals(KEY_DEBUG)) {
                    LOG.info("Class cache key parts of {}: supertype {} mixins {} key {}", internalName, s, superMixins.size(), Long.toHexString(sk));
                }
                h = ClassBytes.mix(ClassBytes.mixStrong(h, s), sk);
            }
            for (String up : ClassHierarchy.supertypesOrEmpty(s)) {
                work.add(up);
            }
        }
        return h == 0 ? 1 : h;
    }

    private long keyOf(List<Object> mixins, String ownTarget) throws Throwable {
        long h = 0x51ED270B27C3F5A7L;
        for (Object m : mixins) {
            String name = (String) mixinClassName.invoke(m);
            int priority = (int) mixinPriority.invoke(m);
            Object config = mixinParent.invoke(m);
            String internal = name.replace('.', '/');
            int slash = internal.lastIndexOf('/');
            long jar = slash < 0 ? 0 : ClassIndex.packageJar(internal.substring(0, slash));
            if (jar == 0 && slash > 0) {
                jar = Fingerprints.packageModule(internal.substring(0, slash));
            }
            if (jar == 0) {
                ZERO_REASON.set("unknown jar of mixin package " + (slash < 0 ? name : internal.substring(0, slash)));
                return 0;
            }
            if (ownTarget != null && !pluginActsOnlyThroughClass(m, name, ownTarget)) {
                Object handle = mixinPlugin.invoke(m);
                Object plugin = handle == null ? null : pluginInstance.invoke(handle);
                ZERO_REASON.set("config plugin " + (plugin == null ? "?" : plugin.getClass().getName()));
                return 0;
            }
            if (ownTarget != null) {
                Object handle = mixinPlugin.invoke(m);
                Object plugin = handle == null ? null : pluginInstance.invoke(handle);
                Recorder r = plugin == null || plugin.getClass().getName().equals(SILICIUM_PLUGIN) ? null : recorder(plugin);
                if (r != null) {
                    h = ClassBytes.mix(h, r.key);
                }
            }
            h = ClassBytes.mixStrong(h, name);
            h = ClassBytes.mix(h, priority);
            MethodHandle cancel = cancellerShouldCancel;
            if (cancel != null) {
                List<String> targets = new ArrayList<>();
                for (Object t : (List<?>) mixinTargetClasses.invoke(m)) {
                    targets.add(String.valueOf(t).replaceAll("/", "."));
                }
                java.util.function.Consumer<String> quiet = c -> { };
                h = ClassBytes.mix(h, (boolean) cancel.invoke(targets, name, quiet) ? 0x0CA1L : 0x0A11L);
            }
            h = ClassBytes.mixStrong(h, (String) configName.invoke(config));
            h = ClassBytes.mix(h, jar);
        }
        return h;
    }

    private boolean pluginActsOnlyThroughClass(Object mixin, String mixinName, String target) throws Throwable {
        Object handle = mixinPlugin.invoke(mixin);
        Object plugin = handle == null ? null : pluginInstance.invoke(handle);
        if (plugin == null) {
            return true;
        }
        MethodHandle classOnly = once(classOnlyPlugins, plugin.getClass(), c -> java.util.Optional.ofNullable(classOnly(plugin, String.class, String.class))).orElse(null);
        if (classOnly != null) {
            return (boolean) classOnly.invoke(mixinName, target);
        }
        if (plugin.getClass().getName().equals(SILICIUM_PLUGIN)) {
            return once(siliciumPluginKnown, plugin.getClass(), MixinCacheSupport::siliciumPluginKnown) && siliciumPluginIdle(mixinName, target);
        }
        if (recorder(plugin) != null) {
            return true;
        }
        return once(pluginEmpty, plugin.getClass(), MixinCacheSupport::emptyApplyHooks);
    }

    // Not computeIfAbsent: working these out can load classes, and the thread that is loading one of them may be waiting for the same map.
    private static <K, V> V once(Map<K, V> known, K key, java.util.function.Function<K, V> make) {
        V value = known.get(key);
        if (value == null) {
            value = make.apply(key);
            V before = known.putIfAbsent(key, value);
            return before != null ? before : value;
        }
        return value;
    }

    static final class Recorder {
        final String name;
        final long key;
        private final Object target;
        private final MethodHandle record, replay;

        private Recorder(String name, long key, Object target, MethodHandle record, MethodHandle replay) {
            this.name = name;
            this.key = key;
            this.target = target;
            this.record = record;
            this.replay = replay;
        }

        byte[] record(String internal) throws Throwable {
            return (byte[]) record.invoke(target, internal);
        }

        boolean replay(String internal, byte[] data) throws Throwable {
            return (boolean) replay.invoke(target, internal, data);
        }
    }

    private static final Recorder NO_RECORDER = new Recorder("", 0, null, null, null);
    private final Map<Class<?>, Recorder> recorderByPlugin = new ConcurrentHashMap<>();
    private final Map<Object, Recorder> recorderByTarget = new java.util.IdentityHashMap<>();

    private Recorder recorder(Object plugin) {
        Recorder r = once(recorderByPlugin, plugin.getClass(), c -> findRecorder(plugin));
        return r == NO_RECORDER ? null : r;
    }

    private Recorder findRecorder(Object plugin) {
        try {
            java.lang.reflect.Method m;
            try {
                m = plugin.getClass().getMethod("argentumClassRecorder");
            } catch (NoSuchMethodException e) {
                return NO_RECORDER;
            }
            if (m.getReturnType() != Object.class || java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                return NO_RECORDER;
            }
            MethodHandles.Lookup l = Internals.lookup();
            Object target = l.unreflect(m).invoke(plugin);
            if (target == null) {
                return NO_RECORDER;
            }
            Class<?> c = target.getClass();
            long key = (long) l.findVirtual(c, "key", MethodType.methodType(long.class)).invoke(target);
            MethodHandle record = l.findVirtual(c, "record", MethodType.methodType(byte[].class, String.class));
            MethodHandle replay = l.findVirtual(c, "replay", MethodType.methodType(boolean.class, String.class, byte[].class));
            Recorder r = new Recorder(c.getName(), ClassBytes.mix(ClassBytes.mixStrong(key, c.getName()), Fingerprints.codeSource(c)),
                    target, record, replay);
            synchronized (recorderByTarget) {
                Recorder known = recorderByTarget.putIfAbsent(target, r);
                if (known != null) {
                    return known;
                }
            }
            LOG.info("Class cache: config plugin {} records what it finds ({}); the targets of its mixins are kept", plugin.getClass().getName(), c.getName());
            return r;
        } catch (Throwable t) {
            LOG.info("Class cache: config plugin {} offers a recorder that does not work ({}); the targets of its mixins are not kept",
                    plugin.getClass().getName(), t.toString());
            return NO_RECORDER;
        }
    }

    List<Recorder> recorders(List<Object> mixins) throws Throwable {
        List<Recorder> out = null;
        for (Object m : mixins) {
            Object handle = mixinPlugin.invoke(m);
            Object plugin = handle == null ? null : pluginInstance.invoke(handle);
            Recorder r = plugin == null || plugin.getClass().getName().equals(SILICIUM_PLUGIN) ? null : recorder(plugin);
            if (r != null) {
                if (out == null) {
                    out = new ArrayList<>(1);
                }
                if (!out.contains(r)) {
                    out.add(r);
                }
            }
        }
        if (out == null) {
            return List.of();
        }
        out.sort(java.util.Comparator.comparing(r -> r.name));
        return out;
    }

    private static final String SILICIUM_PLUGIN = "dev.denismasterherobrine.silicium.core.SiliciumMixinPlugin";

    private final Map<Class<?>, Boolean> siliciumPluginKnown = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Class<?>, java.util.Optional<MethodHandle>> classOnlyPlugins = new ConcurrentHashMap<>();
    private static final Set<String> SILICIUM_POST_APPLY = Set.of("dev.denismasterherobrine.silicium.mixin.prune.",
            ".continuity.ModelWrappingHandlerMixin", "com/mojang/blaze3d/platform/NativeImage", ".NativeImageMixin", "; ",
            "net/minecraft/client/resources/model/ModelBakery", ".ModelBakeryMixin",
            "String.replace", "String.startsWith", "String.endsWith", "String.equals", "String.join", "String.valueOf", "List.isEmpty", "PruneHooks.applied",
            "ContinuityCheck.applied", "FeatureManager.disableAtRuntime", "NativeImagePixelsRewriter.rewrite", "NativeImagePixelsRewriter$Result.problems",
            "SiliciumBootstrap.bakeryAccessClassified", "MixinIntrospector.foreignFieldAccess", "ModelBakeryAccessGuard.recordForeignAccess");

    private static boolean siliciumPluginKnown(Class<?> plugin) {
        ClassNode node = read(plugin);
        if (node == null || !"java/lang/Object".equals(node.superName)) {
            return false;
        }
        boolean pre = false;
        boolean post = false;
        for (MethodNode m : node.methods) {
            if (m.name.equals("preApply")) {
                pre = onlyReturns(m);
            } else if (m.name.equals("postApply")) {
                post = true;
                for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    String fact = null;
                    if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc && ldc.cst instanceof String s) {
                        fact = s;
                    } else if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call) {
                        fact = call.owner.substring(call.owner.lastIndexOf('/') + 1) + "." + call.name;
                    }
                    if (fact != null && !SILICIUM_POST_APPLY.contains(fact)) {
                        LOG.info("Class cache: Silicium's config plugin does more than known ({}); the targets of its mixins are not kept", fact);
                        return false;
                    }
                }
            }
        }
        return pre && post;
    }

    private static boolean siliciumPluginIdle(String mixinName, String target) {
        return !mixinName.startsWith("dev.denismasterherobrine.silicium.mixin.prune.")
                && !mixinName.endsWith(".continuity.ModelWrappingHandlerMixin")
                && !target.equals("com/mojang/blaze3d/platform/NativeImage")
                && !target.equals("net/minecraft/client/resources/model/ModelBakery");
    }

    private static final Set<String> CLASS_NODE_ONLY_PLUGINS = Set.of("malte0811.ferritecore.mixin.config.FerriteMixinConfig",
            "org.embeddedt.modernfix.core.ModernFixMixinPlugin");
    private static final String CONDITIONAL_MIXIN_PLUGIN = ".conditionalmixin.api.mixin.RestrictiveMixinConfigPlugin";

    private static boolean classNodeOnly(String pluginClass) {
        return CLASS_NODE_ONLY_PLUGINS.contains(pluginClass) || pluginClass.endsWith(CONDITIONAL_MIXIN_PLUGIN);
    }

    private static boolean emptyApplyHooks(Class<?> pluginClass) {
        boolean pre = false;
        boolean post = false;
        for (Class<?> c = pluginClass; c != null && c != Object.class && !(pre && post); c = c.getSuperclass()) {
            ClassNode node = read(c);
            if (node == null) {
                return false;
            }
            for (MethodNode m : node.methods) {
                boolean isPre = !pre && m.name.equals("preApply") && m.desc.startsWith("(Ljava/lang/String;Lorg/objectweb/asm/tree/ClassNode;Ljava/lang/String;");
                boolean isPost = !post && m.name.equals("postApply") && m.desc.startsWith("(Ljava/lang/String;Lorg/objectweb/asm/tree/ClassNode;Ljava/lang/String;");
                if (!isPre && !isPost) {
                    continue;
                }
                if ((m.access & Opcodes.ACC_ABSTRACT) == 0 && onlySuperCall(m, node.superName)) {
                    continue;
                }
                if ((m.access & Opcodes.ACC_ABSTRACT) != 0 || !onlyReturns(m) && !classNodeOnly(c.getName())) {
                    LOG.info("Class cache: mixin config plugin {} acts in {}; its targets are not kept", pluginClass.getName(), m.name);
                    return false;
                }
                if (isPre) {
                    pre = true;
                } else {
                    post = true;
                }
            }
        }
        return pre && post;
    }

    private static boolean onlySuperCall(MethodNode m, String superName) {
        int expectedLoad = 0;
        boolean called = false;
        int args = org.objectweb.asm.Type.getArgumentTypes(m.desc).length;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            int op = insn.getOpcode();
            if (op < 0) {
                continue;
            }
            if (!called && op == Opcodes.ALOAD && insn instanceof org.objectweb.asm.tree.VarInsnNode v && v.var == expectedLoad && expectedLoad <= args) {
                expectedLoad++;
            } else if (!called && op == Opcodes.INVOKESPECIAL && expectedLoad == args + 1
                    && insn instanceof org.objectweb.asm.tree.MethodInsnNode call && call.owner.equals(superName)
                    && call.name.equals(m.name) && call.desc.equals(m.desc)) {
                called = true;
            } else if (called && op == Opcodes.RETURN) {
                return insn.getNext() == null || allPseudo(insn.getNext());
            } else {
                return false;
            }
        }
        return false;
    }

    private static boolean allPseudo(AbstractInsnNode from) {
        for (AbstractInsnNode insn = from; insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() >= 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean onlyReturns(MethodNode m) {
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() >= 0 && insn.getOpcode() != Opcodes.RETURN) {
                return false;
            }
        }
        return true;
    }

    private static ClassNode read(Class<?> c) {
        String res = c.getName().replace('.', '/') + ".class";
        try (InputStream in = c.getClassLoader() == null ? ClassLoader.getSystemResourceAsStream(res) : c.getClassLoader().getResourceAsStream(res)) {
            if (in == null) {
                return null;
            }
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        } catch (Exception e) {
            return null;
        }
    }

    boolean replay(String dottedName, byte[] input, byte[] output, List<Object> mixins, List<Rename> renames) throws Throwable {
        Object p = processor();
        if (p == null) {
            throw new IllegalStateException("no Mixin processor");
        }
        ClassNode out = new ClassNode();
        List<IExtension> looking = observers;
        new ClassReader(output).accept(out, looking.isEmpty() ? ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG : 0);
        Set<String> before = new HashSet<>();
        ClassReader in = new ClassReader(input);
        for (String itf : in.getInterfaces()) {
            before.add(itf);
        }
        synchronized (p) {
            if (!renames.isEmpty() && !conform(mixins, renames)) {
                return false;
            }
            Object info = classInfoForName.invoke(dottedName.replace('.', '/'));
            if (info != null) {
                for (MethodNode m : out.methods) {
                    if (merged(m)) {
                        classInfoAddMethod.invoke(info, m);
                    }
                }
                for (String itf : out.interfaces) {
                    if (!before.contains(itf)) {
                        classInfoAddInterface.invoke(info, itf);
                    }
                }
            }
            for (Object m : mixins) {
                configPostApply.invoke(mixinParent.invoke(m), dottedName, (ClassNode) null);
                Object mixinInfo = mixinInfoClassInfo.invoke(m);
                if (mixinInfo != null) {
                    classInfoAddApplied.invoke(mixinInfo, m);
                }
            }
            for (IExtension extension : looking) {
                extension.export(MixinEnvironment.getCurrentEnvironment(), dottedName, false, out);
            }
        }
        return true;
    }

    private static boolean merged(MethodNode m) {
        if (m.visibleAnnotations == null) {
            return false;
        }
        for (AnnotationNode a : m.visibleAnnotations) {
            if (MIXIN_MERGED.equals(a.desc)) {
                return true;
            }
        }
        return false;
    }

}
