package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ClassBytes;
import dev.denismasterherobrine.argentum.launch.patch.Hooks;
import java.io.IOException;
import java.io.Reader;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.neoforged.accesstransformer.AccessTransformer;
import net.neoforged.accesstransformer.AccessTransformerList;
import net.neoforged.accesstransformer.TargetType;
import net.neoforged.accesstransformer.parser.AccessTransformerFiles;
import net.neoforged.accesstransformer.parser.AtParser;
import net.neoforged.accesstransformer.parser.Target;
import net.neoforged.accesstransformer.parser.Transformation;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MarkerFactory;

// FML 10 and 11 build the set of all target classes again for every class the game loads.
final class AccessTransformerPatch {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String PACKAGE = "net.neoforged.accesstransformer.";
    private static final String LIST = PACKAGE + "AccessTransformerList";
    private static final String FILES = PACKAGE + "parser.AccessTransformerFiles";
    private static final String FILES_DESC = "L" + FILES.replace('.', '/') + ";";

    private AccessTransformerPatch() {}

    static void install(LaunchConfig config) {
        try {
            if (config.feature("indexed_access_transformers")) {
                Class<?> neighbour = Class.forName(PACKAGE + "TargetType", false, AccessTransformerPatch.class.getClassLoader());
                if (Hooks.define(neighbour, LIST, AccessTransformerPatch::patchList, a -> Library.answer(a), LOG, "access transformer lookup")) {
                    listPatched = true;
                    LOG.info("Installed indexed access transformer lookup");
                }
            }
            if (config.feature("batched_access_transformers")) {
                Class<?> neighbour = Class.forName(PACKAGE + "parser.Target", false, AccessTransformerPatch.class.getClassLoader());
                if (Hooks.define(neighbour, FILES, AccessTransformerPatch::patchFiles, a -> Library.load(a), LOG, "access transformer loading")) {
                    LOG.info("Installed access transformer loading without a copy per file");
                }
            }
        } catch (Throwable t) {
            LOG.warn("Access transformer patches unavailable (the library does not match expectations)", t);
        }
    }

    private static byte[] patchList(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode targets = Hooks.method(node, "getTargets", "()Ljava/util/Set;");
        MethodNode lookup = Hooks.method(node, "getTransformersForTarget", "(Lorg/objectweb/asm/Type;)Ljava/util/Map;");
        if (targets == null || lookup == null || !Hooks.hasField(node, "atFiles", FILES_DESC)) {
            return null;
        }
        Hooks.replace(node, targets, "java/util/Set", 0);
        Hooks.replace(node, lookup, "java/util/Map", 0, 1);
        return Hooks.write(node);
    }

    private static byte[] patchFiles(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode load = Hooks.method(node, "loadAT", "(Ljava/io/Reader;Ljava/lang/String;)V");
        if (load == null || !Hooks.hasField(node, "accessTransformers", "Ljava/util/Map;") || !Hooks.hasField(node, "targetedClassCache", "Ljava/util/Set;")) {
            return null;
        }
        Hooks.replace(node, load, null, 0, 1, 2);
        return Hooks.write(node);
    }

    // Of the entries for this class; 0 if they are not known here.
    static long fingerprint(String className) {
        Library.Index known = listPatched ? Library.index : null;
        if (known == null) {
            return 0;
        }
        List<String> entries = new ArrayList<>();
        for (Map.Entry<Target, Transformation> e : known.byClass().getOrDefault(className, List.of())) {
            entries.add(e.getKey() + " " + e.getValue().modifier() + " " + e.getValue().finalState());
        }
        entries.sort(null);
        long h = 0x51ED270BL;
        for (String entry : entries) {
            h = ClassBytes.mixStrong(h, entry);
        }
        return h == 0 ? 1 : h;
    }

    private static volatile boolean listPatched;

    // Loaded with the first call of a hook: it links against the classes that have to be patched before they are loaded.
    private static final class Library {
        private static final VarHandle FILES_OF;
        private static final VarHandle ENTRIES_OF;
        private static final VarHandle TARGET_NAMES_OF;

        static {
            try {
                MethodHandles.Lookup lookup = Internals.lookup();
                FILES_OF = lookup.findVarHandle(AccessTransformerList.class, "atFiles", AccessTransformerFiles.class);
                ENTRIES_OF = lookup.findVarHandle(AccessTransformerFiles.class, "accessTransformers", Map.class);
                TARGET_NAMES_OF = lookup.findVarHandle(AccessTransformerFiles.class, "targetedClassCache", Set.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private static volatile Index index;

        // names: the instance the library had when this was built; it has another one after every file it loads.
        private record Index(Set<String> names, Set<Type> targets, Map<String, List<Map.Entry<Target, Transformation>>> byClass) {}

        // {list}: its target classes. {list, type}: the entries for that class.
        static Object answer(Object arguments) {
            Object[] args = (Object[]) arguments;
            AccessTransformerFiles files = (AccessTransformerFiles) FILES_OF.get(args[0]);
            Index known = index;
            if (known == null || known.names() != files.getTargets()) {
                known = index(files);
                index = known;
            }
            if (args.length == 1) {
                return known.targets();
            }
            return transformers(known.byClass().getOrDefault(((Type) args[1]).getClassName(), List.of()));
        }

        private static Index index(AccessTransformerFiles files) {
            Set<String> names = files.getTargets();
            Set<Type> targets = new HashSet<>(names.size() * 2);
            for (String name : names) {
                targets.add(Type.getObjectType(name.replace('.', '/')));
            }
            Map<String, List<Map.Entry<Target, Transformation>>> byClass = new HashMap<>(names.size() * 2);
            for (Map.Entry<Target, Transformation> entry : files.getAccessTransformers().entrySet()) {
                byClass.computeIfAbsent(entry.getKey().className(), k -> new ArrayList<>(4)).add(Map.entry(entry.getKey(), entry.getValue()));
            }
            return new Index(names, Collections.unmodifiableSet(targets), byClass);
        }

        // As the library collects them.
        private static Map<TargetType, Map<String, AccessTransformer<?>>> transformers(List<Map.Entry<Target, Transformation>> entries) {
            return entries.stream().<AccessTransformer<?>>map(e -> AccessTransformer.of(e.getKey(), e.getValue()))
                    .collect(Collectors.groupingBy(AccessTransformer::getType, HashMap::new, Collectors.toMap(AccessTransformer::targetName, Function.identity())));
        }

        // {files, reader, name}. The entries loaded before were valid: only the ones this file touches are checked.
        @SuppressWarnings("unchecked")
        static Object load(Object arguments) {
            Object[] args = (Object[]) arguments;
            AccessTransformerFiles files = (AccessTransformerFiles) args[0];
            Map<Target, Transformation> entries = (Map<Target, Transformation>) ENTRIES_OF.get(files);
            Map<Target, Transformation> touched = new HashMap<>();
            try {
                AtParser.parse((Reader) args[1], (String) args[2], (target, transformation) -> {
                    Transformation before = touched.get(target);
                    if (before == null) {
                        before = entries.get(target);
                    }
                    touched.put(target, before == null ? transformation : before.mergeStates(transformation));
                });
            } catch (IOException e) {
                throw sneaky(e);
            }
            Logger log = LoggerFactory.getLogger(AccessTransformerFiles.class);
            boolean invalid = false;
            for (Map.Entry<Target, Transformation> entry : touched.entrySet()) {
                if (!entry.getValue().isValid()) {
                    invalid = true;
                    log.error(MarkerFactory.getMarker("AXFORM"), "Invalid access transform final state for target {}. Referred in resources {}.",
                            entry.getKey(), entry.getValue().origins());
                }
            }
            if (invalid) {
                throw new IllegalArgumentException("Invalid AT final conflicts");
            }
            entries.putAll(touched);
            TargetNames names = TARGET_NAMES_OF.get(files) instanceof TargetNames ours ? new TargetNames(ours.names) : new TargetNames(new HashSet<>(files.getTargets()));
            touched.keySet().forEach(target -> names.names.add(target.className()));
            TARGET_NAMES_OF.set(files, names);
            log.debug(MarkerFactory.getMarker("AXFORM"), "Loaded access transformer {}", args[2]);
            return null;
        }

        // One growing set, in another instance after every file.
        private static final class TargetNames extends java.util.AbstractSet<String> {
            final Set<String> names;

            TargetNames(Set<String> names) {
                this.names = names;
            }

            @Override
            public boolean contains(Object name) {
                return this.names.contains(name);
            }

            @Override
            public java.util.Iterator<String> iterator() {
                return Collections.unmodifiableSet(this.names).iterator();
            }

            @Override
            public int size() {
                return this.names.size();
            }
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
            throw (T) t;
        }
    }
}
