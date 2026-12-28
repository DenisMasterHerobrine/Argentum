package dev.denismasterherobrine.argentum.launch.layer;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.lang.module.ResolvedModule;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FastResolver {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/layer");
    private static volatile Internal internal;

    private record Internal(MethodHandle newConfiguration, MethodHandle newResolvedModule, MethodHandle targetPlatform,
                            VarHandle parents, VarHandle graph, VarHandle modules, VarHandle nameToModule, VarHandle targetPlatformField) {}

    private FastResolver() {}

    private static volatile Boolean automaticReadsSelf;

    static boolean automaticReadsSelf() {
        Boolean known = automaticReadsSelf;
        if (known != null) {
            return known;
        }
        boolean self = true;
        try {
            Map<String, ModuleReference> refs = new HashMap<>();
            for (String name : List.of("argentum.probe.a", "argentum.probe.b")) {
                ModuleDescriptor d = ModuleDescriptor.newAutomaticModule(name).build();
                refs.put(name, new ModuleReference(d, null) {
                    @Override
                    public java.lang.module.ModuleReader open() {
                        throw new UnsupportedOperationException();
                    }
                });
            }
            ModuleFinder finder = new ModuleFinder() {
                @Override
                public Optional<ModuleReference> find(String name) {
                    return Optional.ofNullable(refs.get(name));
                }

                @Override
                public Set<ModuleReference> findAll() {
                    return Set.copyOf(refs.values());
                }
            };
            Configuration cf = ModuleLayer.boot().configuration().resolve(finder, ModuleFinder.of(), refs.keySet());
            ResolvedModule a = cf.findModule("argentum.probe.a").orElseThrow();
            self = a.reads().contains(a);
        } catch (Throwable t) {
            // keep the JDK 21 behaviour
        }
        automaticReadsSelf = self;
        return self;
    }

    static Configuration resolve(ModuleFinder finder, List<Configuration> parents, Collection<String> roots) throws Throwable {
        return resolve(finder, parents, roots, null);
    }

    // into: a configuration of the JDK to give the result to, or null for a new one. It is left alone when the result is null.
    public static Configuration resolve(ModuleFinder finder, List<Configuration> parents, Collection<String> roots, Configuration into) throws Throwable {
        Internal in = internal();
        Set<ModuleReference> all = finder.findAll();
        if (all.size() != roots.size()) {
            return null;
        }
        Map<String, ModuleReference> nameToReference = new HashMap<>(roots.size() * 2);
        for (String root : roots) {
            Optional<ModuleReference> mref = finder.find(root);
            if (mref.isEmpty() || nameToReference.put(root, mref.get()) != null) {
                return null;
            }
        }
        List<Configuration> ancestors = new ArrayList<>();
        {
            Set<Configuration> seen = new HashSet<>();
            for (Configuration parent : parents) {
                collectConfigurations(parent, seen, ancestors);
            }
        }
        List<ResolvedModule> parentModules = new ArrayList<>();
        Map<String, ResolvedModule> parentByName = new HashMap<>();
        for (Configuration c : ancestors) {
            for (ResolvedModule m : c.modules()) {
                if (parentByName.put(m.name(), m) != null || nameToReference.containsKey(m.name())) {
                    return null;
                }
                parentModules.add(m);
            }
        }
        Configuration cf = into != null ? into : (Configuration) in.newConfiguration().invoke();
        Map<String, ResolvedModule> nameToResolved = new HashMap<>(nameToReference.size() * 2);
        List<ResolvedModule> automatic = new ArrayList<>();
        List<ResolvedModule> explicit = new ArrayList<>();
        for (ModuleReference mref : nameToReference.values()) {
            if (mref.descriptor().isAutomatic() && !mref.descriptor().requires().stream().allMatch(r -> r.name().equals("java.base"))) {
                return null;
            }
            ResolvedModule rm = (ResolvedModule) in.newResolvedModule().invoke(cf, mref);
            nameToResolved.put(rm.name(), rm);
            (mref.descriptor().isAutomatic() ? automatic : explicit).add(rm);
        }
        Map<ResolvedModule, Set<ResolvedModule>> graph = new HashMap<>(nameToResolved.size() * 2);
        Set<ResolvedModule> everything = new LinkedHashSet<>(nameToResolved.size() + parentModules.size());
        everything.addAll(nameToResolved.values());
        everything.addAll(parentModules);
        Set<ResolvedModule> everythingImmutable = Set.copyOf(everything);
        boolean sharedIncludesSelf = automaticReadsSelf();
        for (ResolvedModule m : automatic) {
            if (automatic.size() >= 2 && sharedIncludesSelf) {
                graph.put(m, everythingImmutable);
            } else {
                Set<ResolvedModule> reads = new HashSet<>(everything);
                reads.remove(m);
                graph.put(m, Set.copyOf(reads));
            }
        }
        if (!explicit.isEmpty()) {
            Map<ResolvedModule, Set<ResolvedModule>> requiresTransitive = new HashMap<>();
            for (Configuration c : ancestors) {
                for (ResolvedModule m1 : c.modules()) {
                    for (ModuleDescriptor.Requires r : m1.reference().descriptor().requires()) {
                        if (r.modifiers().contains(ModuleDescriptor.Requires.Modifier.TRANSITIVE)) {
                            c.findModule(r.name()).ifPresent(m2 -> requiresTransitive.computeIfAbsent(m1, k -> new HashSet<>()).add(m2));
                        }
                    }
                }
            }
            List<ResolvedModule> automaticEverywhere = new ArrayList<>(automatic);
            for (ResolvedModule m : parentModules) {
                if (m.reference().descriptor().isAutomatic()) {
                    automaticEverywhere.add(m);
                }
            }
            Map<ResolvedModule, Set<ResolvedModule>> directReads = new HashMap<>();
            for (ResolvedModule m1 : explicit) {
                Set<ResolvedModule> reads = new HashSet<>();
                Set<ResolvedModule> transitive = new HashSet<>();
                for (ModuleDescriptor.Requires r : m1.reference().descriptor().requires()) {
                    ResolvedModule m2 = nameToResolved.get(r.name());
                    if (m2 == null) {
                        m2 = findInParent(parents, r.name());
                        if (m2 == null) {
                            if (r.modifiers().contains(ModuleDescriptor.Requires.Modifier.STATIC)) {
                                continue;
                            }
                            return null;
                        }
                        if (m2.reference().descriptor().isAutomatic()) {
                            for (ResolvedModule d : m2.reads()) {
                                if (d.reference().descriptor().isAutomatic()) {
                                    reads.add(d);
                                }
                            }
                        }
                    }
                    reads.add(m2);
                    if (r.modifiers().contains(ModuleDescriptor.Requires.Modifier.TRANSITIVE)) {
                        transitive.add(m2);
                    }
                }
                directReads.put(m1, reads);
                requiresTransitive.put(m1, transitive);
            }
            for (ResolvedModule m : automatic) {
                Set<ResolvedModule> t = new HashSet<>(automaticEverywhere);
                t.remove(m);
                requiresTransitive.put(m, t);
            }
            for (ResolvedModule m1 : explicit) {
                Set<ResolvedModule> reads = directReads.get(m1);
                ArrayDeque<ResolvedModule> work = new ArrayDeque<>(reads);
                while (!work.isEmpty()) {
                    Set<ResolvedModule> t = requiresTransitive.get(work.poll());
                    if (t != null) {
                        for (ResolvedModule m3 : t) {
                            if (reads.add(m3)) {
                                work.add(m3);
                            }
                        }
                    }
                }
                graph.put(m1, Set.copyOf(reads));
            }
            if (hasCycle(explicit, nameToResolved)) {
                return null;
            }
        }
        if (!exportsConsistent(everything, nameToResolved) || !explicit.stream().allMatch(m -> exportsConsistentFor(m, graph.get(m)))) {
            return null;
        }
        ResolvedModule[] moduleArray = graph.keySet().toArray(new ResolvedModule[0]);
        @SuppressWarnings({"unchecked", "rawtypes"})
        Map.Entry<String, ResolvedModule>[] nameEntries = new Map.Entry[moduleArray.length];
        for (int i = 0; i < moduleArray.length; i++) {
            nameEntries[i] = Map.entry(moduleArray[i].name(), moduleArray[i]);
        }
        String targetPlatform = null;
        for (Configuration parent : parents) {
            String value = (String) in.targetPlatform().invoke(parent);
            if (value != null) {
                if (targetPlatform == null) {
                    targetPlatform = value;
                } else if (!value.equals(targetPlatform)) {
                    return null;
                }
            }
        }
        in.parents().set(cf, List.copyOf(parents));
        in.graph().set(cf, graph);
        in.modules().set(cf, Set.of(moduleArray));
        in.nameToModule().set(cf, Map.ofEntries(nameEntries));
        in.targetPlatformField().set(cf, targetPlatform);
        return cf;
    }

    public static void verify(Configuration fast, Configuration jdk) {
        Map<String, Set<String>> a = readsByName(fast);
        Map<String, Set<String>> b = readsByName(jdk);
        if (a.equals(b)) {
            LOG.info("VERIFY: fast module resolution matches the JDK resolver ({} modules)", a.size());
            return;
        }
        StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
        for (String name : new TreeSet<>(b.keySet())) {
            if (!b.get(name).equals(a.get(name))) {
                Set<String> missing = new TreeSet<>(b.get(name));
                if (a.get(name) != null) missing.removeAll(a.get(name));
                Set<String> extra = a.get(name) == null ? Set.of() : new TreeSet<>(a.get(name));
                extra.removeAll(b.get(name));
                LOG.error("VERIFY MISMATCH: module {} reads differ (missing {}, extra {})", name, missing, extra);
            }
        }
        if (!a.keySet().equals(b.keySet())) {
            LOG.error("VERIFY MISMATCH: module sets differ: fast {} / jdk {}", a.keySet(), b.keySet());
        }
    }

    private static Map<String, Set<String>> readsByName(Configuration cf) {
        Map<String, Set<String>> out = new TreeMap<>();
        for (ResolvedModule m : cf.modules()) {
            out.put(m.name(), m.reads().stream().map(r -> r.name() + "@" + System.identityHashCode(r.configuration())).collect(Collectors.toCollection(TreeSet::new)));
        }
        int fastId = cf.modules().isEmpty() ? 0 : System.identityHashCode(cf);
        Map<String, Set<String>> normalized = new TreeMap<>();
        out.forEach((k, v) -> normalized.put(k, v.stream().map(s -> s.endsWith("@" + fastId) ? s.substring(0, s.lastIndexOf('@')) + "@self" : s)
                .collect(Collectors.toCollection(TreeSet::new))));
        return normalized;
    }

    private static void collectConfigurations(Configuration c, Set<Configuration> seen, List<Configuration> out) {
        if (seen.add(c)) {
            out.add(c);
            for (Configuration p : c.parents()) {
                collectConfigurations(p, seen, out);
            }
        }
    }

    private static ResolvedModule findInParent(List<Configuration> parents, String name) {
        for (Configuration parent : parents) {
            Optional<ResolvedModule> m = parent.findModule(name);
            if (m.isPresent()) {
                return m.get();
            }
        }
        return null;
    }

    private static boolean hasCycle(List<ResolvedModule> explicit, Map<String, ResolvedModule> nameToResolved) {
        Set<ResolvedModule> visited = new HashSet<>();
        for (ResolvedModule m : explicit) {
            if (cycleFrom(m, nameToResolved, visited, new HashSet<>())) {
                return true;
            }
        }
        return false;
    }

    private static boolean cycleFrom(ResolvedModule m, Map<String, ResolvedModule> nameToResolved, Set<ResolvedModule> visited, Set<ResolvedModule> path) {
        if (visited.contains(m)) {
            return false;
        }
        if (!path.add(m)) {
            return true;
        }
        for (ModuleDescriptor.Requires r : m.reference().descriptor().requires()) {
            ResolvedModule other = nameToResolved.get(r.name());
            if (other != null && other != m && cycleFrom(other, nameToResolved, visited, path)) {
                return true;
            }
        }
        path.remove(m);
        visited.add(m);
        return false;
    }

    private static boolean exportsConsistent(Set<ResolvedModule> everything, Map<String, ResolvedModule> thisConfiguration) {
        Map<String, ModuleDescriptor> supplier = new HashMap<>(16384);
        for (ResolvedModule m : everything) {
            ModuleDescriptor d = m.reference().descriptor();
            if (d.isAutomatic()) {
                for (String pn : d.packages()) {
                    ModuleDescriptor other = supplier.putIfAbsent(pn, d);
                    if (other != null && other != d) {
                        return false;
                    }
                }
            } else {
                for (ModuleDescriptor.Exports e : d.exports()) {
                    if (!e.isQualified()) {
                        ModuleDescriptor other = supplier.putIfAbsent(e.source(), d);
                        if (other != null && other != d) {
                            return false;
                        }
                    }
                }
            }
        }
        for (ResolvedModule m : everything) {
            ModuleDescriptor d = m.reference().descriptor();
            if (d.isAutomatic()) {
                continue;
            }
            for (ModuleDescriptor.Exports e : d.exports()) {
                if (e.isQualified()) {
                    for (String target : e.targets()) {
                        ResolvedModule t = thisConfiguration.get(target);
                        if (t != null && t.reference().descriptor().isAutomatic()) {
                            ModuleDescriptor other = supplier.get(e.source());
                            if (other != null && other != d) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        for (ResolvedModule m : thisConfiguration.values()) {
            ModuleDescriptor d = m.reference().descriptor();
            if (!d.isAutomatic()) {
                for (String pn : d.packages()) {
                    ModuleDescriptor other = supplier.get(pn);
                    if (other != null && other != d) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean exportsConsistentFor(ResolvedModule m1, Set<ResolvedModule> reads) {
        ModuleDescriptor descriptor1 = m1.reference().descriptor();
        Set<String> names = new HashSet<>();
        names.add(descriptor1.name());
        Map<String, ModuleDescriptor> packageToExporter = new HashMap<>();
        for (String pn : descriptor1.packages()) {
            packageToExporter.put(pn, descriptor1);
        }
        for (ResolvedModule endpoint : reads) {
            ModuleDescriptor descriptor2 = endpoint.reference().descriptor();
            if (descriptor2 != descriptor1 && !names.add(descriptor2.name())) {
                return false;
            }
            if (descriptor2.isAutomatic()) {
                if (descriptor2 != descriptor1) {
                    for (String source : descriptor2.packages()) {
                        if (packageToExporter.putIfAbsent(source, descriptor2) != null) {
                            return false;
                        }
                    }
                }
            } else {
                for (ModuleDescriptor.Exports export : descriptor2.exports()) {
                    if (export.isQualified() && !export.targets().contains(descriptor1.name())) {
                        continue;
                    }
                    if (packageToExporter.putIfAbsent(export.source(), descriptor2) != null) {
                        return false;
                    }
                }
            }
        }
        for (String service : descriptor1.uses()) {
            if (!packageToExporter.containsKey(packageName(service))) {
                return false;
            }
        }
        for (ModuleDescriptor.Provides provides : descriptor1.provides()) {
            if (!packageToExporter.containsKey(packageName(provides.service()))) {
                return false;
            }
        }
        return true;
    }

    private static String packageName(String cn) {
        int index = cn.lastIndexOf('.');
        return (index == -1) ? "" : cn.substring(0, index);
    }

    private static Internal internal() throws ReflectiveOperationException {
        Internal in = internal;
        if (in == null) {
            MethodHandles.Lookup lookup = Internals.lookup();
            MethodHandle newConfiguration = lookup.findConstructor(Configuration.class, MethodType.methodType(void.class));
            MethodHandle newResolvedModule = lookup.findConstructor(ResolvedModule.class,
                    MethodType.methodType(void.class, Configuration.class, ModuleReference.class));
            MethodHandle targetPlatform = lookup.findVirtual(Configuration.class, "targetPlatform", MethodType.methodType(String.class));
            VarHandle parents = lookup.findVarHandle(Configuration.class, "parents", List.class);
            VarHandle graph = lookup.findVarHandle(Configuration.class, "graph", Map.class);
            VarHandle modules = lookup.findVarHandle(Configuration.class, "modules", Set.class);
            VarHandle nameToModule = lookup.findVarHandle(Configuration.class, "nameToModule", Map.class);
            VarHandle targetPlatformField = lookup.findVarHandle(Configuration.class, "targetPlatform", String.class);
            // A field this class does not know would silently keep its default.
            Set<String> unknown = new java.util.TreeSet<>(Internals.instanceFieldNames(Configuration.class));
            unknown.removeAll(Set.of("parents", "graph", "modules", "nameToModule", "targetPlatform", "allConfigurations"));
            if (!unknown.isEmpty()) {
                throw new IllegalStateException("java.lang.module.Configuration has unknown fields " + unknown);
            }
            in = new Internal(newConfiguration, newResolvedModule, targetPlatform, parents, graph, modules, nameToModule, targetPlatformField);
            internal = in;
        }
        return in;
    }

    public static void probe() throws ReflectiveOperationException {
        internal();
    }
}
