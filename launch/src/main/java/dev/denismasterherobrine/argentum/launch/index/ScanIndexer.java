package dev.denismasterherobrine.argentum.launch.index;

import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ScanIndexer {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/index");
    private static final String ONLY_IN = "Lnet/neoforged/api/distmarker/OnlyIn;";
    private static final String ONLY_INS = "Lnet/neoforged/api/distmarker/OnlyIns;";
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private ScanIndexer() {}

    public static void startOnce() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(ScanIndexer::run, "argentum-scan-indexer");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run() {
        try {
            LoadingModList list = FMLLoader.getLoadingModList();
            for (int i = 0; list == null && i < 3000; i++) {
                Thread.sleep(10);
                list = FMLLoader.getLoadingModList();
            }
            if (list == null) {
                LOG.warn("LoadingModList never became available; dist cleaner gate stays passive");
                return;
            }
            StartupTimeline.mark("index.start");
            int files = 0;
            int classes = 0;
            for (ModFileInfo info : list.getModFiles()) {
                ModFile file = info.getFile();
                try {
                    long before = System.nanoTime();
                    ModFileScanData data = file.getScanResult();
                    if (LOG.isDebugEnabled() && data != null && (!(file instanceof dev.denismasterherobrine.argentum.launch.scan.CachedModFile) || System.nanoTime() - before > 20_000_000L)) {
                        LOG.debug("Scan of {} ({}, {} classes) was waited for {} ms", file.getFileName(), file.getClass().getSimpleName(), data.getClasses().size(),
                                (System.nanoTime() - before) / 1_000_000L);
                    }
                    if (data != null) {
                        classes += index(data, jarIdentity(file));
                        files++;
                    }
                } catch (Throwable t) {
                    LOG.debug("Scan result unavailable for {} (its classes stay unindexed)", file.getFileName(), t);
                }
            }
            complete = true;
            StartupTimeline.mark("index.complete (" + files + " files, " + classes + " classes, " + ClassIndex.indexedPackages() + " packages)");
        } catch (Throwable t) {
            LOG.warn("Scan indexing failed; dist cleaner gate stays passive for unindexed jars", t);
        }
    }

    private static volatile boolean complete;

    public static boolean complete() {
        return complete;
    }

    static long jarIdentity(ModFile file) {
        try {
            java.nio.file.Path path = file.getFilePath();
            if (path.getFileSystem() == java.nio.file.FileSystems.getDefault()) {
                long h = 0x2545F4914F6CDD1DL + 31L * dev.denismasterherobrine.argentum.launch.scan.ScanCache.stablePath(path).hashCode();
                java.nio.file.attribute.BasicFileAttributes a = java.nio.file.Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class);
                return mix(mix(h, a.size()), dev.denismasterherobrine.argentum.launch.scan.JarStamp.of(path, a));
            }
            // Nested jar: which copy FML picks varies between launches, so not keyed by location.
            if (file.getDiscoveryAttributes().parent() instanceof ModFile) {
                java.nio.file.Path name = path.getFileName();
                long h = 0x4E5354L + 31L * (name == null ? path.toString() : name.toString()).hashCode();
                return mix(h, java.nio.file.Files.size(path));
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long mix(long h, long v) {
        h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h * 0xBF58476D1CE4E5B9L;
    }

    public static int index(ModFileScanData data) {
        return index(data, 0);
    }

    public static int index(ModFileScanData data, long jarIdentity) {
        Map<String, Set<String>> byPackage = new HashMap<>();
        Set<String> needing = new HashSet<>();
        for (ModFileScanData.AnnotationData annotation : data.getAnnotations()) {
            String desc = annotation.annotationType().getDescriptor();
            if (ONLY_IN.equals(desc) || ONLY_INS.equals(desc)) {
                needing.add(annotation.clazz().getInternalName());
            }
        }
        int count = 0;
        for (ModFileScanData.ClassData cls : data.getClasses()) {
            Type type = cls.clazz();
            if (type == null) {
                continue;
            }
            String internal = type.getInternalName();
            Set<String> interfaces = new HashSet<>();
            if (cls.interfaces() != null) {
                for (Type itf : cls.interfaces()) {
                    interfaces.add(itf.getInternalName());
                }
            }
            ClassHierarchy.add(internal, cls.parent() == null ? null : cls.parent().getInternalName(), interfaces);
            int slash = internal.lastIndexOf('/');
            if (slash < 0) {
                continue;
            }
            Set<String> set = byPackage.computeIfAbsent(internal.substring(0, slash), k -> new HashSet<>());
            if (needing.contains(internal)) {
                set.add(internal);
            }
            count++;
        }
        byPackage.forEach(ClassIndex::addPackage);
        if (jarIdentity != 0) {
            ClassIndex.addJar(jarIdentity);
            for (String pkg : byPackage.keySet()) {
                ClassIndex.addPackageJar(pkg, jarIdentity);
            }
        }
        return count;
    }
}
