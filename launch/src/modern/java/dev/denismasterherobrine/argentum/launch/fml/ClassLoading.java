package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ClassPreloader;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.MixinPrefetch;
import dev.denismasterherobrine.argentum.launch.gate.MixinSession;
import dev.denismasterherobrine.argentum.launch.gate.MixinTargetIndex;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.patch.Hooks;
import dev.denismasterherobrine.argentum.launch.patch.MixinTransformerPatch;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Set;
import net.neoforged.fml.classloading.ModuleClassLoader;
import net.neoforged.fml.classloading.transformation.ClassTransformer;
import net.neoforged.fml.classloading.transformation.TransformingClassLoader;
import net.neoforged.fml.loading.mixin.FMLMixinClassProcessor;
import net.neoforged.fml.loading.mixin.MixinFacade;
import net.neoforged.neoforgespi.transformation.BytecodeProvider;
import net.neoforged.neoforgespi.transformation.ClassProcessor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;

// Hooks into the way classes get from the jars through FML's processors and Mixin into the game.
final class ClassLoading {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/classes");
    private static final String MIXIN = "net.neoforged.fml.loading.mixin.";
    private static final String TRANSFORMATION = "net.neoforged.fml.classloading.transformation.";
    private static final String TRANSFORM_DESC = "([BLjava/lang/String;Lnet/neoforged/neoforgespi/transformation/ProcessorName;"
            + "L" + TRANSFORMATION.replace('.', '/') + "ClassHierarchyRecomputationContext;)[B";
    private static final String ORIGINAL = "argentum$original";

    private static boolean transformerHooked;
    private static boolean processorHooked;
    private static boolean providerHooked;

    private ClassLoading() {}

    static void install(LaunchConfig config) {
        boolean cache = config.feature("class_cache");
        boolean gate = config.feature("mixin_gate");
        boolean prefetch = config.feature("prefetch_mixin_classes");
        boolean preload = config.feature("preload_classes");
        if (!cache && !gate && !prefetch && !preload) {
            return;
        }
        try {
            ClassLoader loader = ClassLoading.class.getClassLoader();
            Class<?> mixin = Class.forName(MIXIN + "FMLAuditTrail", false, loader);
            Class<?> transformation = Class.forName(TRANSFORMATION + "ClassHierarchyRecomputationContext", false, loader);
            // Everything else starts from here.
            if (!Hooks.define(mixin, MIXIN + "MixinFacade", ClassLoading::patchFacade, a -> Running.facade((Object[]) a), LOG, "start of Mixin")) {
                return;
            }
            processorHooked = Hooks.define(mixin, MIXIN + "FMLMixinClassProcessor", ClassLoading::patchProcessor,
                    a -> Running.claims((Object[]) a), LOG, "question whether Mixin wants a class");
            if (prefetch) {
                providerHooked = Hooks.define(mixin, MIXIN + "FMLClassBytecodeProvider", ClassLoading::patchProvider,
                        a -> Running.classNode((Object[]) a), LOG, "class reads of Mixin");
            }
            if (cache || prefetch || preload) {
                transformerHooked = Hooks.define(transformation, TRANSFORMATION + "ClassTransformer", ClassLoading::patchTransformer,
                        a -> ((Object[]) a).length == 2 ? Running.read((Object[]) a) : Running.transform((Object[]) a), LOG, "class transformer");
            }
        } catch (Throwable t) {
            LOG.warn("The loader's class loading does not match expectations; classes are loaded as usual", t);
        }
    }

    // {facade, mods, class loader} before Mixin's configs are read, {facade} when they are registered.
    private static byte[] patchFacade(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode m = Hooks.method(node, "finishInitialization", "(Lnet/neoforged/fml/loading/LoadingModList;L" + TRANSFORMATION.replace('.', '/') + "TransformingClassLoader;)V");
        if (m == null || !Hooks.tellAtEnd(node, m, 0)) {
            return null;
        }
        Hooks.tellFirst(node, m, 0, 1, 2);
        return Hooks.write(node);
    }

    private static byte[] patchProcessor(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode m = Hooks.method(node, "processesClass", "(Lorg/objectweb/asm/Type;)Z");
        if (m == null || !Hooks.hasField(node, "transformer", "Lorg/spongepowered/asm/mixin/transformer/IMixinTransformer;")) {
            return null;
        }
        Hooks.askFirst(node, m);
        return Hooks.write(node);
    }

    private static byte[] patchProvider(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode m = Hooks.method(node, "getClassNode", "(Ljava/lang/String;ZI)Lorg/objectweb/asm/tree/ClassNode;");
        if (m == null || !Hooks.hasField(node, "bytecodeProvider", "Lnet/neoforged/neoforgespi/transformation/BytecodeProvider;")) {
            return null;
        }
        Hooks.askFirst(node, m);
        return Hooks.write(node);
    }

    private static byte[] patchTransformer(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode m = Hooks.method(node, "transform", TRANSFORM_DESC);
        if (m == null) {
            return null;
        }
        // Its one read of the class: from what was parsed before, if that is there.
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals("org/objectweb/asm/ClassReader") && call.name.equals("accept")
                    && call.desc.equals("(Lorg/objectweb/asm/ClassVisitor;I)V")) {
                MethodNode read = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$read",
                        "(Lorg/objectweb/asm/ClassReader;Lorg/objectweb/asm/ClassVisitor;I)V", null, null);
                Hooks.unlessAnswered(node, read, call);
                m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, read.name, read.desc, false));
                node.methods.add(read);
                break;
            }
        }
        m.name = ORIGINAL;
        MethodNode hooked = new MethodNode(m.access, "transform", TRANSFORM_DESC, null, null);
        hooked.maxLocals = 5;
        Hooks.replace(node, hooked, "[B", 0, 1, 2, 3, 4);
        node.methods.add(hooked);
        return Hooks.write(node);
    }

    static Object mixinTransformer() throws Throwable {
        return Running.mixinTransformer();
    }

    static boolean mixinUntargeted(String className) {
        return Running.untargeted(className);
    }

    static void readAhead(String className) {
        ReadAhead ahead = Running.readAhead;
        if (ahead != null) {
            ahead.want(className);
        }
    }

    static void mixinLoaded(Type type) {
        Running.loadedElsewhere(type);
    }

    // Loaded with the first call of a hook: it links against the patched classes.
    static final class Running {
        private static final MethodHandle ORIGINAL_TRANSFORM;
        private static final MethodHandle TRANSFORMER_OF;

        static {
            try {
                var lookup = Internals.lookup();
                ORIGINAL_TRANSFORM = transformerHooked ? lookup.findVirtual(ClassTransformer.class, ORIGINAL,
                        MethodType.fromMethodDescriptorString(TRANSFORM_DESC, ClassTransformer.class.getClassLoader())) : null;
                TRANSFORMER_OF = lookup.findGetter(FMLMixinClassProcessor.class, "transformer", IMixinTransformer.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private static volatile FMLMixinClassProcessor processor;
        private static volatile MixinTargetIndex index;
        private static volatile FmlClassCache cache;
        private static volatile MixinPrefetch prefetch;
        private static volatile boolean recording;
        private static volatile ReadAhead readAhead;
        private static TransformingClassLoader gameLoader;

        private Running() {}

        static Object facade(Object[] args) {
            LaunchConfig config = LaunchConfig.get();
            try {
                if (args.length == 3) {
                    begin(config, (MixinFacade) args[0], (TransformingClassLoader) args[2]);
                } else {
                    configsRegistered(config);
                }
            } catch (Throwable t) {
                LOG.warn("Part of Argentum's class loading stays off", t);
            }
            return null;
        }

        private static void begin(LaunchConfig config, MixinFacade facade, TransformingClassLoader loader) throws Throwable {
            processor = facade.getClassProcessor();
            ScanIndexer.startOnce();
            ClassHierarchy.gamePackages(gamePackages(loader));
            if (processorHooked && config.feature("mixin_gate")) {
                index = new MixinTargetIndex();
                MixinTransformerPatch.claims(index::ownClaims);
            }
            // Without the index a preloading thread could end up inside Mixin.
            if (transformerHooked && config.feature("class_cache") && index != null) {
                if (config.feature("class_cache_mixin")) {
                    Object transformer = mixinTransformer();
                    MixinSession.pin(transformer, transformer);
                }
                cache = FmlClassCache.open(config, loader);
            }
            gameLoader = loader;
        }

        private static void configsRegistered(LaunchConfig config) throws Throwable {
            if (providerHooked && transformerHooked && config.feature("prefetch_mixin_classes")) {
                Object reader = MixinService.getService().getBytecodeProvider();
                BytecodeProvider beforeMixin = (BytecodeProvider) Internals.getField(reader, reader.getClass(), "bytecodeProvider", BytecodeProvider.class);
                prefetch = MixinPrefetch.start(beforeMixin::getByteCode, config.verify);
            }
            if (transformerHooked && index != null && ClassPreloader.enabled()) {
                recording = true;
                readAhead = new ReadAhead(gameLoader);
                ClassPreloader.start(gameLoader);
            }
        }

        @SuppressWarnings("unchecked")
        private static Set<String> gamePackages(TransformingClassLoader loader) throws Throwable {
            return ((Map<String, ?>) Internals.getField(loader, ModuleClassLoader.class, "packageLookup", Map.class)).keySet();
        }

        static Object classNode(Object[] args) {
            MixinPrefetch p = prefetch;
            if (p == null || !(boolean) args[2]) {
                return null;
            }
            return p.take((String) args[1], (int) args[3]);
        }

        static Object claims(Object[] args) {
            MixinTargetIndex known = index;
            if (known == null) {
                return null;
            }
            String name = ((Type) args[1]).getClassName();
            Boolean claims = known.claims(name);
            if (claims == null) {
                // Not known, or a wrapper that is not: other mods' code is not made for many threads.
                ClassPreloader.decline();
            } else if (claims) {
                StartupTimeline.MIXIN_DELEGATED.incrementAndGet();
            } else {
                StartupTimeline.MIXIN_SKIPPED.incrementAndGet();
            }
            return claims;
        }

        static Object transform(Object[] args) {
            FmlClassCache c = cache;
            byte[] input = (byte[]) args[1];
            String name = (String) args[2];
            boolean loading = args[3] == null;
            if (loading && recording && input.length > 0) {
                ClassPreloader.record(name);
            }
            byte[] out = c == null ? null : c.transform(args);
            if (out == null) {
                if (ClassPreloader.loading() && !untargeted(name)) {
                    ClassPreloader.decline();
                }
                out = original(args);
            }
            MixinPrefetch p = prefetch;
            if (p != null && loading && p.prepared()) {
                prefetch = null;
                p.finish();
            }
            return out;
        }

        // {reader, visitor}: anything but null if the visitor has the class already.
        static Object read(Object[] args) {
            ReadAhead ahead = readAhead;
            return ahead != null && args[1] instanceof ClassNode node && ahead.fill((ClassReader) args[0], node) ? Boolean.TRUE : null;
        }

        static byte[] original(Object[] args) {
            try {
                return (byte[]) ORIGINAL_TRANSFORM.invokeWithArguments(args);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        static Object mixinTransformer() throws Throwable {
            FMLMixinClassProcessor p = processor;
            return p == null ? null : TRANSFORMER_OF.invoke(p);
        }

        static boolean untargeted(String className) {
            MixinTargetIndex known = index;
            return known != null && Boolean.FALSE.equals(known.claims(className));
        }

        static void loadedElsewhere(Type type) {
            FMLMixinClassProcessor p = processor;
            if (p != null) {
                p.afterProcessing(new ClassProcessor.AfterProcessingContext(type));
            }
        }
    }
}
