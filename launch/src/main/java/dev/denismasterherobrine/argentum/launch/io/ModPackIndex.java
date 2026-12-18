package dev.denismasterherobrine.argentum.launch.io;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.file.FileSystem;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModPackIndex {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/io");
    private static final String UNION_FS = "cpw.mods.niofs.union.UnionFileSystem";
    private static final String[] UNINDEXABLE = new String[0];
    private static final Map<FileSystem, String[]> INDEXES = new ConcurrentHashMap<>();
    private static final AtomicLong ANSWERED = new AtomicLong();
    private static final AtomicLong FILES = new AtomicLong();
    private static volatile Handles handles;
    private static volatile boolean failed;
    private static volatile boolean reported;

    private ModPackIndex() {}

    public static boolean enabled() {
        LaunchConfig config = LaunchConfig.get();
        return !config.disabled && config.feature("indexed_mod_packs");
    }

    public static Stream<Path> find(Path start) {
        if (failed || start == null) {
            return null;
        }
        FileSystem fs = start.getFileSystem();
        if (!fs.getClass().getName().equals(UNION_FS)) {
            return null;
        }
        String[] names = INDEXES.computeIfAbsent(fs, ModPackIndex::build);
        if (names == UNINDEXABLE) {
            return null;
        }
        String prefix = start.toString();
        if (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        if (!ModuleResourceIndex.simple(prefix) || !(prefix.startsWith("assets/") || prefix.startsWith("data/") || prefix.equals("assets") || prefix.equals("data"))) {
            return null;
        }
        ANSWERED.incrementAndGet();
        int exact = Arrays.binarySearch(names, prefix);
        if (exact >= 0) {
            return Stream.of(start);
        }
        String under = prefix + "/";
        int from = -(Arrays.binarySearch(names, under)) - 1;
        if (from < 0) {
            from = -from - 1;
        }
        int to = from;
        while (to < names.length && names[to].startsWith(under)) {
            to++;
        }
        if (from == to) {
            return Stream.empty();
        }
        List<Path> paths = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            paths.add(fs.getPath(names[i]));
        }
        return paths.stream();
    }

    public static String[] names(Path packRoot) {
        if (failed || packRoot == null || packRoot.getNameCount() != 0) {
            return null;
        }
        FileSystem fs = packRoot.getFileSystem();
        if (!fs.getClass().getName().equals(UNION_FS)) {
            return null;
        }
        String[] names = INDEXES.computeIfAbsent(fs, ModPackIndex::build);
        if (names == UNINDEXABLE) {
            return null;
        }
        ANSWERED.incrementAndGet();
        return names;
    }

    public static boolean absentUnderRoot(Path packRoot, String relative) {
        if (failed || packRoot == null || packRoot.getNameCount() != 0) {
            return false;
        }
        FileSystem fs = packRoot.getFileSystem();
        if (!fs.getClass().getName().equals(UNION_FS)) {
            return false;
        }
        return absentIn(fs, relative);
    }

    public static boolean definitelyAbsent(Path path) {
        if (failed || path == null) {
            return false;
        }
        FileSystem fs = path.getFileSystem();
        if (!fs.getClass().getName().equals(UNION_FS)) {
            return false;
        }
        String name = path.toString();
        if (name.startsWith("/")) {
            name = name.substring(1);
        }
        return absentIn(fs, name);
    }

    private static boolean absentIn(FileSystem fs, String name) {
        String[] names = INDEXES.computeIfAbsent(fs, ModPackIndex::build);
        if (names == UNINDEXABLE) {
            return false;
        }
        if (!ModuleResourceIndex.simple(name) || !(name.startsWith("assets/") || name.startsWith("data/"))) {
            return false;
        }
        if (Arrays.binarySearch(names, name) >= 0) {
            return false;
        }
        String under = name + "/";
        int at = -(Arrays.binarySearch(names, under)) - 1;
        if (at >= 0 && at < names.length && names[at].startsWith(under)) {
            return false;
        }
        ABSENT.incrementAndGet();
        return true;
    }

    private static final AtomicLong ABSENT = new AtomicLong();

    public static void verify(Path start, List<Path> indexed, List<Path> walked) {
        Set<Path> a = new HashSet<>(indexed);
        Set<Path> b = new HashSet<>(walked);
        if (!a.equals(b)) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            Set<Path> missing = new HashSet<>(b);
            missing.removeAll(a);
            Set<Path> extra = new HashSet<>(a);
            extra.removeAll(b);
            LOG.error("VERIFY MISMATCH: mod pack index for {} in {}: missing {} extra {}", start, start.getFileSystem(),
                    missing.stream().limit(5).collect(Collectors.toList()), extra.stream().limit(5).collect(Collectors.toList()));
        }
    }

    private static final Map<FileSystem, String[]> PREBUILT = new ConcurrentHashMap<>();

    static void prebuilt(FileSystem zip, List<String> packFiles) {
        if (packFiles == null) {
            PREBUILT.put(zip, UNINDEXABLE);
            return;
        }
        String[] sorted = packFiles.toArray(String[]::new);
        Arrays.sort(sorted);
        PREBUILT.put(zip, sorted);
    }

    private static String[] build(FileSystem union) {
        try {
            Handles h = handles();
            if (h == null) {
                return UNINDEXABLE;
            }
            if (h.filter.invoke(union) != null) {
                return UNINDEXABLE;
            }
            List<?> bases = (List<?>) h.basepaths.invoke(union);
            if (bases.size() != 1) {
                return UNINDEXABLE;
            }
            Object meta = ((Map<?, ?>) h.embedded.invoke(union)).get(bases.get(0));
            if (meta == null) {
                return UNINDEXABLE;
            }
            FileSystem zip = (FileSystem) h.metadataFs.invoke(meta);
            String[] ready = PREBUILT.remove(zip);
            if (ready != null) {
                if (ready != UNINDEXABLE) {
                    FILES.addAndGet(ready.length);
                    report();
                }
                return ready;
            }
            Path root = zip.getPath("/");
            List<String> names = new ArrayList<>(1024);
            boolean[] odd = new boolean[1];
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.getNameCount() == 1) {
                        String top = dir.getFileName().toString();
                        if (!top.equals("assets") && !top.equals("data")) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.getNameCount() > 1 && attrs.isRegularFile()) {
                        String name = root.relativize(file).toString();
                        if (!ModuleResourceIndex.simple(name)) {
                            odd[0] = true;
                            return FileVisitResult.TERMINATE;
                        }
                        names.add(name);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            if (odd[0]) {
                return UNINDEXABLE;
            }
            String[] sorted = names.toArray(String[]::new);
            Arrays.sort(sorted);
            FILES.addAndGet(sorted.length);
            report();
            return sorted;
        } catch (IOException | RuntimeException e) {
            return UNINDEXABLE;
        } catch (Throwable t) {
            failed = true;
            LOG.debug("Mod pack index off", t);
            return UNINDEXABLE;
        }
    }

    private static void report() {
        if (!reported) {
            reported = true;
            StartupTimeline.addSection(() -> {
                StringBuilder sb = new StringBuilder("Mod resource packs\n");
                StartupTimeline.row(sb, "packs indexed", INDEXES.values().stream().filter(v -> v != UNINDEXABLE).count());
                StartupTimeline.row(sb, "packs walked as before", INDEXES.values().stream().filter(v -> v == UNINDEXABLE).count());
                StartupTimeline.row(sb, "files indexed", FILES.get());
                StartupTimeline.row(sb, "listings answered from the index", ANSWERED.get());
                StartupTimeline.row(sb, "missing files answered from the index", ABSENT.get());
                return sb.toString();
            });
        }
    }

    private record Handles(MethodHandle filter, MethodHandle basepaths, MethodHandle embedded, MethodHandle metadataFs) {}

    private static Handles handles() {
        Handles h = handles;
        if (h != null || failed) {
            return h;
        }
        try {
            ClassLoader sjh = Class.forName("cpw.mods.jarhandling.SecureJar").getClassLoader();
            Class<?> ufs = Class.forName(UNION_FS, false, sjh);
            Class<?> metadata = Class.forName(UNION_FS + "$EmbeddedFileSystemMetadata", false, sjh);
            MethodHandles.Lookup l = Internals.lookup();
            h = new Handles(
                    l.findVirtual(ufs, "getFilesystemFilter", java.lang.invoke.MethodType.methodType(Class.forName("cpw.mods.niofs.union.UnionPathFilter", false, sjh)))
                            .asType(java.lang.invoke.MethodType.methodType(Object.class, FileSystem.class)),
                    l.findGetter(ufs, "basepaths", List.class).asType(java.lang.invoke.MethodType.methodType(List.class, FileSystem.class)),
                    l.findGetter(ufs, "embeddedFileSystems", Map.class).asType(java.lang.invoke.MethodType.methodType(Map.class, FileSystem.class)),
                    l.findGetter(metadata, "fs", FileSystem.class).asType(java.lang.invoke.MethodType.methodType(FileSystem.class, Object.class)));
            handles = h;
            return h;
        } catch (Throwable t) {
            failed = true;
            LOG.info("Mod pack index off: union file system internals differ ({})", t.toString());
            return null;
        }
    }
}
