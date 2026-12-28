package dev.denismasterherobrine.argentum.launch.index;

import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import dev.denismasterherobrine.argentum.launch.scan.CachedModFile;
import dev.denismasterherobrine.argentum.launch.scan.JarStamp;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Fills the class indexes from FML's scan of the mods.
public final class NeoForgeScans {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/index");
    private static final String ONLY_IN = "Lnet/neoforged/api/distmarker/OnlyIn;";
    private static final String ONLY_INS = "Lnet/neoforged/api/distmarker/OnlyIns;";

    private NeoForgeScans() {}

    public static String index(NeoForgeBackend backend) throws InterruptedException {
        LoadingModList list = backend.modList();
        for (int i = 0; list == null && i < 3000; i++) {
            Thread.sleep(10);
            list = backend.modList();
        }
        if (list == null) {
            return null;
        }
        StartupTimeline.mark("index.start");
        int files = 0;
        int classes = 0;
        for (ModFileInfo info : list.getModFiles()) {
            ModFile file = info.getFile();
            try {
                long before = System.nanoTime();
                ModFileScanData data = file.getScanResult();
                if (LOG.isDebugEnabled() && data != null && (!(file instanceof CachedModFile) || System.nanoTime() - before > 20_000_000L)) {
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
        return files + " files, " + classes + " classes, " + ClassIndex.indexedPackages() + " packages";
    }

    private static long jarIdentity(ModFile file) {
        try {
            Path path = file.getFilePath();
            if (path.getFileSystem() == FileSystems.getDefault()) {
                long h = 0x2545F4914F6CDD1DL + 31L * JarStamp.stablePath(path).hashCode();
                BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
                return mix(mix(h, a.size()), JarStamp.of(path, a));
            }
            // Nested jar: which copy FML picks varies between launches, so not keyed by location.
            if (file.getDiscoveryAttributes().parent() instanceof ModFile) {
                Path name = path.getFileName();
                long h = 0x4E5354L + 31L * (name == null ? path.toString() : name.toString()).hashCode();
                return mix(h, Files.size(path));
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


    private static int index(ModFileScanData data, long jarIdentity) {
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
