package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ClassBytes;
import dev.denismasterherobrine.argentum.launch.cache.ClassCache;
import dev.denismasterherobrine.argentum.launch.cache.ClassCacheStore;
import dev.denismasterherobrine.argentum.launch.cache.ClassPreloader;
import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.cache.Fingerprints;
import dev.denismasterherobrine.argentum.launch.cache.MixinCacheSupport;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.MixinTargetIndex;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import net.neoforged.accesstransformer.AccessTransformerList;
import net.neoforged.fml.classloading.transformation.ClassProcessorAuditLog;
import net.neoforged.fml.classloading.transformation.ClassProcessorSet;
import net.neoforged.fml.classloading.transformation.ClassTransformer;
import net.neoforged.fml.classloading.transformation.TransformingClassLoader;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.transformation.ClassProcessor;
import net.neoforged.neoforgespi.transformation.ClassProcessorIds;
import net.neoforged.neoforgespi.transformation.ProcessorName;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.MixinEnvironment;

// The class cache on FML's own class processors.
final class FmlClassCache extends ClassCache {
    private static final String ACCESS_TRANSFORMER = "neoforge:access_transformer";
    // Since FML 12 Mixin reads classes as they are before this one, not before "mixin".
    private static final ProcessorName MIXIN_FRAME_CONTEXT = new ProcessorName("neoforge", "mixin_frame_context");
    // NeoForge's own: they depend on nothing but the class and NeoForge's version.
    private static final String NEOFORGE_COREMODS = "net.neoforged.neoforge.coremods.";

    private final ClassProcessorSet processors;
    private final ClassProcessorAuditLog auditTrail;
    private final MethodHandle audit;

    private FmlClassCache(ClassCacheStore store, long loadNanos, MixinCacheSupport mixin, boolean verify, ClassProcessorSet processors,
                          ClassProcessorAuditLog auditTrail, MethodHandle audit) {
        super(store, loadNanos, mixin, verify);
        this.processors = processors;
        this.auditTrail = auditTrail;
        this.audit = audit;
    }

    static FmlClassCache open(LaunchConfig config, TransformingClassLoader loader) {
        long start = System.nanoTime();
        try {
            var lookup = Internals.lookup();
            ClassTransformer transformer = (ClassTransformer) lookup.findGetter(TransformingClassLoader.class, "classTransformer", ClassTransformer.class).invoke(loader);
            ClassProcessorSet processors = (ClassProcessorSet) lookup.findGetter(ClassTransformer.class, "processors", ClassProcessorSet.class).invoke(transformer);
            ClassProcessorAuditLog audit = (ClassProcessorAuditLog) lookup.findGetter(ClassTransformer.class, "auditTrail", ClassProcessorAuditLog.class).invoke(transformer);
            MethodHandle forProcessor = Arrays.stream(ClassProcessorAuditLog.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals("forClassProcessor") && m.getParameterCount() == 2).findFirst()
                    .map(m -> {
                        try {
                            return lookup.unreflect(m);
                        } catch (IllegalAccessException e) {
                            throw new IllegalStateException(e);
                        }
                    }).orElseThrow();
            Path dir = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("classes");
            ClassCacheStore store = ClassCacheStore.open(dir, environment(processors), EarlyCache.takeStore());
            FmlClassCache cache = new FmlClassCache(store, System.nanoTime() - start, mixinSupport(config), config.verify, processors, audit, forProcessor);
            cache.started(start);
            return cache;
        } catch (Throwable t) {
            LOG.warn("Class cache unavailable (the loader's internals differ); classes are transformed as usual", t);
            return null;
        }
    }

    private static long environment(ClassProcessorSet processors) throws Throwable {
        long h = ClassBytes.mixStrong(0x0123456789ABCDEFL, "fml-format-" + FORMAT);
        h = ClassBytes.mixStrong(h, System.getProperty("java.vm.version"));
        for (Class<?> code : List.of(ClassCache.class, FMLLoader.class, MixinEnvironment.class, ClassReader.class, AccessTransformerList.class)) {
            h = ClassBytes.mix(h, Fingerprints.codeSource(code));
        }
        FMLLoader loader = FMLLoader.getCurrent();
        h = ClassBytes.mixStrong(h, String.valueOf(loader.getDist()));
        h = ClassBytes.mixStrong(h, loader.getVersionInfo().neoForgeVersion());
        h = ClassBytes.mixStrong(h, loader.getVersionInfo().mcVersion());
        List<?> sorted = (List<?>) Internals.lookup().findGetter(ClassProcessorSet.class, "sortedProcessors", List.class).invoke(processors);
        for (Object processor : sorted) {
            h = ClassBytes.mixStrong(h, ((ClassProcessor) processor).name() + " " + processor.getClass().getName().replaceAll("[/@].*", ""));
        }
        // Their classes are not in the scan index: a changed hierarchy in one would go unnoticed.
        TreeSet<String> libraries = new TreeSet<>();
        for (IModFile library : loader.getLoadingModList().getGameLibraries()) {
            Path file = library.getFilePath();
            libraries.add(file.getFileName() + " " + java.nio.file.Files.size(file));
        }
        for (String library : libraries) {
            h = ClassBytes.mixStrong(h, library);
        }
        return mixinProperties(h);
    }

    // {transformer, class bytes, class name, up to which processor, hierarchy}. Null: the loader's own way.
    byte[] transform(Object[] args) {
        return transform(args, false);
    }

    // ahead: see Plan.
    private byte[] transform(Object[] args, boolean ahead) {
        byte[] input = (byte[]) args[1];
        ProcessorName upTo = (ProcessorName) args[3];
        int reasonId = upTo == null ? 0 : upTo.equals(ClassProcessorIds.MIXIN) || upTo.equals(MIXIN_FRAME_CONTEXT) ? 1
                : upTo.equals(ClassProcessorIds.COMPUTING_FRAMES) ? COMPUTING_FRAMES : -1;
        if (!active || input.length == 0 || reasonId < 0) {
            return null;
        }
        String name = (String) args[2];
        Type type = Type.getObjectType(name.replace('.', '/'));
        List<ClassProcessor> claims = processors.transformersFor(type, false, upTo);
        if (claims.isEmpty()) {
            return verify && reasonId == 0 ? checked(args, name, input) : input;
        }
        Plan plan;
        try {
            plan = plan(type, name, claims);
            plan.ahead = ahead;
        } catch (ClassPreloader.Declined e) {
            throw e;
        } catch (Throwable t) {
            disable(t);
            return null;
        }
        plan.owner = claims;
        String reason = ClassCacheStore.REASONS[reasonId];
        return cached(input, name, reason, reasonId, type, plan, () -> verify && reasonId == 0 ? checked(args, name, null) : ClassLoading.Running.original(args),
                () -> transform(args, true));
    }

    // Verify mode: what the loader makes of the class when Mixin itself is asked, compared with what the index led to.
    private static byte[] checked(Object[] args, String name, byte[] expected) {
        byte[] indexed = expected != null ? expected : ClassLoading.Running.original(args);
        if (!ClassLoading.mixinUntargeted(name)) {
            return indexed;
        }
        byte[] plain = MixinTargetIndex.withoutIndex(() -> ClassLoading.Running.original(args));
        if (!Arrays.equals(plain, indexed)) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: Mixin changes {}, which the target index does not know", name);
        }
        return plain;
    }

    private Plan plan(Type type, String name, List<ClassProcessor> claims) throws Throwable {
        Plan plan = new Plan();
        long key = 0x6A09E667F3BCC909L;
        for (ClassProcessor processor : claims) {
            ProcessorName id = processor.name();
            if (id.equals(ClassProcessorIds.COMPUTING_FRAMES)) {
                continue;
            }
            key = ClassBytes.mixStrong(key, id.toString());
            if (id.equals(ClassProcessorIds.MIXIN)) {
                plan.mixinClaims = true;
            } else if (id.toString().equals(ACCESS_TRANSFORMER)) {
                long entries = AccessTransformerPatch.fingerprint(name);
                if (entries == 0) {
                    plan.why = "access transformers not indexed";
                    return plan;
                }
                key = ClassBytes.mix(key, entries);
            } else if (processor.getClass().getName().startsWith(NEOFORGE_COREMODS)) {
                key = ClassBytes.mix(key, Fingerprints.codeSource(processor.getClass()));
            } else {
                // Another mod's: not made for many threads.
                ClassPreloader.decline();
                plan.why = "class processor " + id;
                return plan;
            }
        }
        return withMixins(plan, type.getInternalName(), name, key);
    }

    @Override
    protected void served(Plan plan, Type type, boolean changed) throws Throwable {
        if (changed) {
            // Crash reports name the processors that changed a class.
            for (Object processor : (List<?>) plan.owner) {
                if (!((ClassProcessor) processor).name().equals(ClassProcessorIds.COMPUTING_FRAMES)) {
                    Object trail = audit.invoke(auditTrail, type.getClassName(), (ClassProcessor) processor);
                    REWRITES.get(trail.getClass()).invoke(trail);
                }
            }
        }
    }

    private static final ClassValue<MethodHandle> REWRITES = new ClassValue<>() {
        @Override
        protected MethodHandle computeValue(Class<?> trail) {
            try {
                return Internals.lookup().findVirtual(trail, "rewrites", MethodType.methodType(void.class)).asType(MethodType.methodType(void.class, Object.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    };
}
