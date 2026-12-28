package dev.denismasterherobrine.argentum.launch.patch;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AccessTransformerIndex {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String ENGINE = "net.neoforged.accesstransformer.AccessTransformerEngineImpl";
    private static final String LIST = "net.neoforged.accesstransformer.parser.AccessTransformerList";
    private static final String GENERATED = "net/neoforged/accesstransformer/parser/ArgentumIndexedAccessTransformerList";
    private static final String TYPE_DESC = "Lorg/objectweb/asm/Type;";
    private static final String CHAR_STREAM_DESC = "Lorg/antlr/v4/runtime/CharStream;";

    private static volatile Handles handles;
    private static volatile Index index;
    private static volatile IncrementalLoader loader;

    private record Handles(MethodHandle entries, MethodHandle asmType, MethodHandle getTarget, MethodHandle targetType, MethodHandle targetName) {}

    private record Index(Object list, Map<Object, List<Object>> byType) {}

    private AccessTransformerIndex() {}

    public static void install() {
        if (!LaunchConfig.get().feature("indexed_access_transformers")) {
            return;
        }
        try {
            if (!Internals.available()) {
                throw new IllegalStateException("loader internals unavailable", Internals.initFailure());
            }
            ILaunchPluginService plugin = Launcher.INSTANCE.environment().findLaunchPlugin("accesstransformer")
                    .orElseThrow(() -> new IllegalStateException("no accesstransformer launch plugin"));
            MethodHandles.Lookup lookup = Internals.lookup();
            Object engine = lookup.unreflectGetter(plugin.getClass().getField("engine")).invoke(plugin);
            if (engine == null || !engine.getClass().getName().equals(ENGINE)) {
                throw new IllegalStateException("unexpected access transformer engine " + (engine == null ? null : engine.getClass().getName()));
            }
            Class<?> listClass;
            try {
                listClass = Class.forName(LIST, false, engine.getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                newer = Newer.of(lookup, engine);
                LOG.info("This loader has a newer access transformer library; its own lookup is used");
                return;
            }
            Field masterList = engine.getClass().getDeclaredField("masterList");
            if (masterList.getType() != listClass || Modifier.isStatic(masterList.getModifiers())) {
                throw new IllegalStateException("unexpected masterList field " + masterList);
            }
            Object current = lookup.unreflectGetter(masterList).invoke(engine);
            if (current == null || current.getClass() != listClass) {
                LOG.info("The access transformer list is already replaced ({}); indexed access transformers disabled",
                        current == null ? null : current.getClass().getName());
                return;
            }
            handles = probe(lookup, listClass);
            Class<?> generated = lookup.in(listClass).defineClass(generateSubclass(listClass));
            Internals.setStatic(generated, "LOOKUP", BiFunction.class, (BiFunction<Object, Object, Object>) AccessTransformerIndex::lookup);
            Internals.setStatic(generated, "LOADED", Consumer.class, (Consumer<Object>) list -> index = null);
            if (LaunchConfig.get().feature("batched_access_transformers")) {
                try {
                    loader = IncrementalLoader.probe(lookup, listClass);
                    Internals.setStatic(generated, "LOAD", BiFunction.class, (BiFunction<Object, Object, Object>) AccessTransformerIndex::load);
                } catch (Throwable t) {
                    LOG.warn("Incremental access transformer loading unavailable; each file is merged the original way", t);
                }
            }
            Object replacement = lookup.findConstructor(generated, MethodType.methodType(void.class)).invoke();
            Internals.copyFields(current, replacement, listClass, Object.class);
            Internals.setField(engine, masterList, replacement);
            AccessTransformerIndex.masterList = replacement;
            Class<?> typeClass = Class.forName("org.objectweb.asm.Type", false, listClass.getClassLoader());
            TYPE_GET = lookup.findStatic(typeClass, "getObjectType", MethodType.methodType(typeClass, String.class));
            LOG.info("Installed indexed access transformer lookup");
        } catch (Throwable t) {
            LOG.warn("Indexed access transformers unavailable (library internals do not match expectations); the original lookup is used", t);
        }
    }

    private static Handles probe(MethodHandles.Lookup lookup, Class<?> listClass) throws ReflectiveOperationException {
        ClassLoader cl = listClass.getClassLoader();
        Class<?> typeClass = Class.forName("org.objectweb.asm.Type", false, cl);
        Class<?> targetClass = Class.forName("net.neoforged.accesstransformer.Target", false, cl);
        Class<?> atClass = Class.forName("net.neoforged.accesstransformer.AccessTransformer", false, cl);
        Class<?> targetTypeClass = Class.forName("net.neoforged.accesstransformer.TargetType", false, cl);
        Set<String> expectedFields = Set.of("LOGGER", "AXFORM_MARKER", "accessTransformers", "targetedClassCache");
        for (Field f : listClass.getDeclaredFields()) {
            if (!expectedFields.contains(f.getName())) {
                throw new IllegalStateException("unexpected field " + f);
            }
        }
        listClass.getMethod("getTransformersForTarget", typeClass);
        listClass.getMethod("loadAT", Class.forName("org.antlr.v4.runtime.CharStream", false, cl));
        return new Handles(
                lookup.findGetter(listClass, "accessTransformers", Map.class),
                lookup.findVirtual(targetClass, "getASMType", MethodType.methodType(typeClass)),
                lookup.findVirtual(atClass, "getTarget", MethodType.methodType(targetClass)),
                lookup.findVirtual(targetClass, "getType", MethodType.methodType(targetTypeClass)),
                lookup.findVirtual(targetClass, "targetName", MethodType.methodType(String.class)));
    }

    private static Object lookup(Object list, Object type) {
        try {
            Handles h = handles;
            Index idx = index;
            if (idx == null || idx.list() != list) {
                idx = buildIndex(h, list);
            }
            Map<Object, Map<String, Object>> result = group(h, idx.byType().get(type));
            if (LaunchConfig.get().verify) {
                verify(h, list, type, result);
            }
            return result;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static Object load(Object list, Object stream) {
        IncrementalLoader l = loader;
        if (l == null) {
            return null;
        }
        try {
            l.load(list, stream);
            return Boolean.TRUE;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static void parseAhead(net.neoforged.fml.loading.moddiscovery.ModFile mod) {
        IncrementalLoader l = loader;
        if (l == null) {
            return;
        }
        dev.denismasterherobrine.argentum.launch.Threads.pool().execute(() -> {
            try {
                List<? extends net.neoforged.neoforgespi.language.IConfigurable> entries = mod.getModFileInfo().getConfig().getConfigList("accessTransformers");
                List<String> names = new ArrayList<>();
                if (entries.isEmpty()) {
                    names.add("META-INF/accesstransformer.cfg");
                } else {
                    for (var e : entries) {
                        e.<String>getConfigElement("file").ifPresent(names::add);
                    }
                }
                for (String name : names) {
                    java.nio.file.Path path = mod.findResource(name);
                    if (java.nio.file.Files.exists(path)) {
                        l.parseAhead(path);
                    }
                }
            } catch (Throwable t) {
                // parsed when FML loads it
            }
        });
    }

    private static final class IncrementalLoader {
        private final MethodHandle sourceName, lexerNew, tokensNew, parserNew, addErrorListener, errorListenerNew, file, accept,
                visitorNew, visitorResult, merge, invalid, entries, targetsGetter, targetsSetter, getTarget, asmType, origins;
        private final org.slf4j.Logger logger;
        private final Object marker;
        private final MethodHandle fromPath;
        private final Map<String, java.util.Queue<List<Object>>> ahead = new java.util.concurrent.ConcurrentHashMap<>();
        private volatile Object ownTargets;

        private IncrementalLoader(MethodHandle[] h, org.slf4j.Logger logger, Object marker) {
            this.sourceName = h[0];
            this.lexerNew = h[1];
            this.tokensNew = h[2];
            this.parserNew = h[3];
            this.addErrorListener = h[4];
            this.errorListenerNew = h[5];
            this.file = h[6];
            this.accept = h[7];
            this.visitorNew = h[8];
            this.visitorResult = h[9];
            this.merge = h[10];
            this.invalid = h[11];
            this.entries = h[12];
            this.targetsGetter = h[13];
            this.targetsSetter = h[14];
            this.getTarget = h[15];
            this.asmType = h[16];
            this.origins = h[17];
            this.fromPath = h[18];
            this.logger = logger;
            this.marker = marker;
        }

        static IncrementalLoader probe(MethodHandles.Lookup lookup, Class<?> listClass) throws Throwable {
            ClassLoader cl = listClass.getClassLoader();
            Class<?> charStream = Class.forName("org.antlr.v4.runtime.CharStream", false, cl);
            Class<?> intStream = Class.forName("org.antlr.v4.runtime.IntStream", false, cl);
            Class<?> tokenSource = Class.forName("org.antlr.v4.runtime.TokenSource", false, cl);
            Class<?> tokenStream = Class.forName("org.antlr.v4.runtime.TokenStream", false, cl);
            Class<?> commonTokenStream = Class.forName("org.antlr.v4.runtime.CommonTokenStream", false, cl);
            Class<?> recognizer = Class.forName("org.antlr.v4.runtime.Recognizer", false, cl);
            Class<?> errorListener = Class.forName("org.antlr.v4.runtime.ANTLRErrorListener", false, cl);
            Class<?> parseTree = Class.forName("org.antlr.v4.runtime.tree.ParseTree", false, cl);
            Class<?> parseTreeVisitor = Class.forName("org.antlr.v4.runtime.tree.ParseTreeVisitor", false, cl);
            Class<?> lexer = Class.forName("net.neoforged.accesstransformer.generated.AtLexer", false, cl);
            Class<?> parser = Class.forName("net.neoforged.accesstransformer.generated.AtParser", false, cl);
            Class<?> fileContext = Class.forName("net.neoforged.accesstransformer.generated.AtParser$FileContext", false, cl);
            Class<?> atErrorListener = Class.forName("net.neoforged.accesstransformer.parser.AtParserErrorListener", false, cl);
            Class<?> visitor = Class.forName("net.neoforged.accesstransformer.parser.AccessTransformVisitor", false, cl);
            Class<?> at = Class.forName("net.neoforged.accesstransformer.AccessTransformer", false, cl);
            Class<?> target = Class.forName("net.neoforged.accesstransformer.Target", false, cl);
            Class<?> type = Class.forName("org.objectweb.asm.Type", false, cl);
            MethodHandle[] h = {
                    lookup.findVirtual(intStream, "getSourceName", MethodType.methodType(String.class)),
                    lookup.findConstructor(lexer, MethodType.methodType(void.class, charStream)),
                    lookup.findConstructor(commonTokenStream, MethodType.methodType(void.class, tokenSource)),
                    lookup.findConstructor(parser, MethodType.methodType(void.class, tokenStream)),
                    lookup.findVirtual(recognizer, "addErrorListener", MethodType.methodType(void.class, errorListener)),
                    lookup.findConstructor(atErrorListener, MethodType.methodType(void.class)),
                    lookup.findVirtual(parser, "file", MethodType.methodType(fileContext)),
                    lookup.findVirtual(parseTree, "accept", MethodType.methodType(Object.class, parseTreeVisitor)),
                    lookup.findConstructor(visitor, MethodType.methodType(void.class, String.class)),
                    lookup.findVirtual(visitor, "getAccessTransformers", MethodType.methodType(List.class)),
                    lookup.findVirtual(listClass, "mergeAccessTransformers", MethodType.methodType(void.class, List.class, Map.class, String.class)),
                    lookup.findVirtual(listClass, "invalidTransformers", MethodType.methodType(List.class, HashMap.class)),
                    lookup.findGetter(listClass, "accessTransformers", Map.class),
                    lookup.findGetter(listClass, "targetedClassCache", Set.class),
                    lookup.findSetter(listClass, "targetedClassCache", Set.class),
                    lookup.findVirtual(at, "getTarget", MethodType.methodType(target)),
                    lookup.findVirtual(target, "getASMType", MethodType.methodType(type)),
                    lookup.findVirtual(at, "getOrigins", MethodType.methodType(List.class)),
                    lookup.findStatic(Class.forName("org.antlr.v4.runtime.CharStreams", false, cl), "fromPath",
                            MethodType.methodType(charStream, java.nio.file.Path.class)),
            };
            org.slf4j.Logger logger = (org.slf4j.Logger) lookup.findStaticGetter(listClass, "LOGGER", org.slf4j.Logger.class).invoke();
            Object marker = lookup.findStaticGetter(listClass, "AXFORM_MARKER", org.slf4j.Marker.class).invoke();
            return new IncrementalLoader(h, logger, marker);
        }

        private List<Object> parse(Object stream, String source) throws Throwable {
            Object parser = parserNew.invoke(tokensNew.invoke(lexerNew.invoke(stream)));
            addErrorListener.invoke(parser, errorListenerNew.invoke());
            Object fileContext = file.invoke(parser);
            Object visitor = visitorNew.invoke(source);
            accept.invoke(fileContext, visitor);
            @SuppressWarnings("unchecked")
            List<Object> parsed = (List<Object>) visitorResult.invoke(visitor);
            return parsed;
        }

        void parseAhead(java.nio.file.Path path) throws Throwable {
            Object stream = fromPath.invoke(path);
            String source = (String) sourceName.invoke(stream);
            String text = stream.toString();
            List<Object> parsed = parse(stream, source);
            ahead.computeIfAbsent(source + '|' + text, k -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(parsed);
        }

        void load(Object list, Object stream) throws Throwable {
            String source = (String) sourceName.invoke(stream);
            org.slf4j.Marker m = (org.slf4j.Marker) marker;
            logger.debug(m, "Loading access transformer {}", source);
            var known = ahead.get(source + '|' + stream);
            List<Object> parsed = known == null ? null : known.poll();
            if (parsed == null) {
                parsed = parse(stream, source);
            } else if (LaunchConfig.get().verify) {
                List<Object> fresh = parse(stream, source);
                if (!String.valueOf(fresh).equals(String.valueOf(parsed))) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: access transformer {} was parsed differently ahead of time", source);
                }
                parsed = fresh;
            }

            @SuppressWarnings("unchecked")
            Map<Object, Object> all = (Map<Object, Object>) entries.invoke(list);
            HashMap<Object, Object> touched = new HashMap<>();
            for (Object at : parsed) {
                Object t = getTarget.invoke(at);
                if (!touched.containsKey(t)) {
                    Object existing = all.get(t);
                    if (existing != null) {
                        touched.put(t, existing);
                    }
                }
            }
            merge.invoke(list, parsed, touched, source);
            @SuppressWarnings("unchecked")
            List<Object> bad = (List<Object>) invalid.invoke(list, touched);
            if (!bad.isEmpty()) {
                for (Object at : bad) {
                    logger.error(m, "Invalid access transform final state for target {}. Referred in resources {}.", getTarget.invoke(at), origins.invoke(at));
                }
                throw new IllegalArgumentException("Invalid AT final conflicts");
            }
            if (LaunchConfig.get().verify) {
                verifyMerge(list, all, parsed, touched, source);
            }
            all.putAll(touched);
            @SuppressWarnings("unchecked")
            Set<Object> targets = (Set<Object>) targetsGetter.invoke(list);
            if (targets != ownTargets) {
                targets = new java.util.HashSet<>(targets);
                ownTargets = targets;
                targetsSetter.invoke(list, targets);
            }
            for (Object t : touched.keySet()) {
                targets.add(asmType.invoke(t));
            }
            logger.debug(m, "Loaded access transformer {}", source);
        }

        private void verifyMerge(Object list, Map<Object, Object> before, List<Object> parsed, Map<Object, Object> touched, String source) throws Throwable {
            HashMap<Object, Object> full = new HashMap<>(before);
            merge.invoke(list, parsed, full, source);
            HashMap<Object, Object> incremental = new HashMap<>(before);
            incremental.putAll(touched);
            boolean same = full.size() == incremental.size();
            if (same) {
                for (Map.Entry<Object, Object> e : full.entrySet()) {
                    Object other = incremental.get(e.getKey());
                    if (other == null || !String.valueOf(other).equals(String.valueOf(e.getValue()))) {
                        same = false;
                        break;
                    }
                }
            }
            if (!same) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: incremental access transformer merge of {} differs from the full merge", source);
            }
        }
    }

    private static volatile Object masterList;

    // The entries of the library since version 11, for keys only.
    private static final class Newer {
        private final Object files;
        private final MethodHandle entries, className, modifier, finalState;
        private volatile Map<String, Long> byClass;
        private volatile int indexed = -1;

        private Newer(MethodHandles.Lookup lookup, Object files) throws ReflectiveOperationException {
            ClassLoader loader = files.getClass().getClassLoader();
            Class<?> target = Class.forName("net.neoforged.accesstransformer.parser.Target", false, loader);
            Class<?> change = Class.forName("net.neoforged.accesstransformer.parser.Transformation", false, loader);
            this.files = files;
            this.entries = lookup.findVirtual(files.getClass(), "getAccessTransformers", MethodType.methodType(Map.class));
            this.className = lookup.findVirtual(target, "className", MethodType.methodType(String.class));
            this.modifier = lookup.unreflect(change.getMethod("modifier"));
            this.finalState = lookup.unreflect(change.getMethod("finalState"));
        }

        static Newer of(MethodHandles.Lookup lookup, Object engine) {
            try {
                Object list = lookup.unreflectGetter(engine.getClass().getDeclaredField("masterList")).invoke(engine);
                return new Newer(lookup, lookup.unreflectGetter(list.getClass().getDeclaredField("atFiles")).invoke(list));
            } catch (Throwable t) {
                LOG.info("The entries of the access transformer library are not readable; classes they change are not kept ({})", t.toString());
                return null;
            }
        }

        long fingerprint(String internalName) throws Throwable {
            Map<?, ?> all = (Map<?, ?>) entries.invoke(files);
            Map<String, Long> index = byClass;
            if (index == null || indexed != all.size()) {
                Map<String, List<String>> texts = new HashMap<>();
                for (Map.Entry<?, ?> e : all.entrySet()) {
                    texts.computeIfAbsent((String) className.invoke(e.getKey()), k -> new ArrayList<>(4))
                            .add(e.getKey() + " " + modifier.invoke(e.getValue()) + " " + finalState.invoke(e.getValue()));
                }
                index = new HashMap<>(texts.size() * 2);
                for (Map.Entry<String, List<String>> e : texts.entrySet()) {
                    index.put(e.getKey(), text(e.getValue()));
                }
                byClass = index;
                indexed = all.size();
            }
            return index.getOrDefault(internalName.replace('/', '.'), 1L);
        }
    }

    private static volatile Newer newer;

    private static long text(List<String> texts) {
        java.util.Collections.sort(texts);
        long fp = 0x1F2E3D4C5B6A7988L;
        for (String t : texts) {
            for (int i = 0; i < t.length(); i++) {
                fp = 31 * fp + t.charAt(i);
            }
            fp = fp * 0x9E3779B97F4A7C15L + t.hashCode();
        }
        return fp == 0 ? 2 : fp;
    }

    public static long fingerprint(String internalName) {
        Newer n = newer;
        if (n != null) {
            try {
                return n.fingerprint(internalName);
            } catch (Throwable t) {
                return 0;
            }
        }
        Handles h = handles;
        Object list = masterList;
        if (h == null || list == null) {
            return 0;
        }
        try {
            Index idx = index;
            if (idx == null || idx.list() != list) {
                idx = buildIndex(h, list);
            }
            Object type = TYPE_GET.invoke(internalName);
            List<Object> entries = idx.byType().get(type);
            if (entries == null) {
                return 1;
            }
            List<String> texts = new ArrayList<>(entries.size());
            for (Object at : entries) {
                texts.add(String.valueOf(at));
            }
            return text(texts);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static volatile MethodHandle TYPE_GET;

    private static Map<Object, Map<String, Object>> group(Handles h, List<Object> entries) throws Throwable {
        Map<Object, Map<String, Object>> result = new HashMap<>();
        if (entries != null) {
            for (Object at : entries) {
                Object target = h.getTarget().invoke(at);
                Object targetType = h.targetType().invoke(target);
                if (targetType == null) {
                    throw new NullPointerException("element cannot be mapped to a null key");
                }
                String name = (String) h.targetName().invoke(target);
                Object previous = result.computeIfAbsent(targetType, k -> new HashMap<>()).putIfAbsent(name, at);
                if (previous != null) {
                    throw new IllegalStateException(String.format("Duplicate key %s (attempted merging values %s and %s)", name, previous, at));
                }
            }
        }
        return result;
    }

    private static void verify(Handles h, Object list, Object type, Map<Object, Map<String, Object>> indexed) throws Throwable {
        List<Object> all = new ArrayList<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) h.entries().invoke(list)).entrySet()) {
            if (type.equals(h.asmType().invoke(e.getKey()))) {
                all.add(e.getValue());
            }
        }
        Map<Object, Map<String, Object>> scanned = group(h, all);
        if (!scanned.equals(indexed)) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: indexed access transformers for {}: {} instead of {}", type, indexed, scanned);
        }
    }

    private static synchronized Index buildIndex(Handles h, Object list) throws Throwable {
        Index idx = index;
        if (idx != null && idx.list() == list) {
            return idx;
        }
        IncrementalLoader l = loader;
        if (l != null && !l.ahead.isEmpty()) {
            l.ahead.clear();
        }
        Map<?, ?> entries = (Map<?, ?>) h.entries().invoke(list);
        Map<Object, List<Object>> byType = new HashMap<>();
        for (Map.Entry<?, ?> e : entries.entrySet()) {
            byType.computeIfAbsent(h.asmType().invoke(e.getKey()), k -> new ArrayList<>()).add(e.getValue());
        }
        idx = new Index(list, byType);
        index = idx;
        return idx;
    }

    private static byte[] generateSubclass(Class<?> listClass) {
        String superName = listClass.getName().replace('.', '/');
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_FINAL, GENERATED, null, superName, null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, "LOOKUP", "Ljava/util/function/BiFunction;", null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, "LOADED", "Ljava/util/function/Consumer;", null, null).visitEnd();

        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();

        String lookupDesc = "(" + TYPE_DESC + ")Ljava/util/Map;";
        MethodVisitor m = cw.visitMethod(Opcodes.ACC_PUBLIC, "getTransformersForTarget", lookupDesc, null, null);
        m.visitCode();
        Label original = new Label();
        m.visitFieldInsn(Opcodes.GETSTATIC, GENERATED, "LOOKUP", "Ljava/util/function/BiFunction;");
        m.visitInsn(Opcodes.DUP);
        m.visitJumpInsn(Opcodes.IFNULL, original);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/BiFunction", "apply", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
        m.visitInsn(Opcodes.DUP);
        m.visitJumpInsn(Opcodes.IFNULL, original);
        m.visitTypeInsn(Opcodes.CHECKCAST, "java/util/Map");
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(original);
        m.visitFrame(Opcodes.F_FULL, 2, new Object[] {GENERATED, "org/objectweb/asm/Type"}, 1, new Object[] {"java/lang/Object"});
        m.visitInsn(Opcodes.POP);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "getTransformersForTarget", lookupDesc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, "LOAD", "Ljava/util/function/BiFunction;", null, null).visitEnd();
        String loadDesc = "(" + CHAR_STREAM_DESC + ")V";
        MethodVisitor l = cw.visitMethod(Opcodes.ACC_PUBLIC, "loadAT", loadDesc, null, null);
        l.visitCode();
        Label viaSuper = new Label();
        Label notify = new Label();
        Label done = new Label();
        l.visitFieldInsn(Opcodes.GETSTATIC, GENERATED, "LOAD", "Ljava/util/function/BiFunction;");
        l.visitVarInsn(Opcodes.ASTORE, 2);
        l.visitVarInsn(Opcodes.ALOAD, 2);
        l.visitJumpInsn(Opcodes.IFNULL, viaSuper);
        l.visitVarInsn(Opcodes.ALOAD, 2);
        l.visitVarInsn(Opcodes.ALOAD, 0);
        l.visitVarInsn(Opcodes.ALOAD, 1);
        l.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/BiFunction", "apply", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
        l.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/Boolean", "TRUE", "Ljava/lang/Boolean;");
        l.visitJumpInsn(Opcodes.IF_ACMPEQ, notify);
        l.visitLabel(viaSuper);
        l.visitFrame(Opcodes.F_FULL, 3, new Object[] {GENERATED, "org/antlr/v4/runtime/CharStream", "java/util/function/BiFunction"}, 0, new Object[0]);
        l.visitVarInsn(Opcodes.ALOAD, 0);
        l.visitVarInsn(Opcodes.ALOAD, 1);
        l.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "loadAT", loadDesc, false);
        l.visitLabel(notify);
        l.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        l.visitFieldInsn(Opcodes.GETSTATIC, GENERATED, "LOADED", "Ljava/util/function/Consumer;");
        l.visitVarInsn(Opcodes.ASTORE, 3);
        l.visitVarInsn(Opcodes.ALOAD, 3);
        l.visitJumpInsn(Opcodes.IFNULL, done);
        l.visitVarInsn(Opcodes.ALOAD, 3);
        l.visitVarInsn(Opcodes.ALOAD, 0);
        l.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/Consumer", "accept", "(Ljava/lang/Object;)V", true);
        l.visitLabel(done);
        l.visitFrame(Opcodes.F_APPEND, 1, new Object[] {"java/util/function/Consumer"}, 0, null);
        l.visitInsn(Opcodes.RETURN);
        l.visitMaxs(3, 4);
        l.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }
}
