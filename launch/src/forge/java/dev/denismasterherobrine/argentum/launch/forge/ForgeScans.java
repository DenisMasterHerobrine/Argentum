package dev.denismasterherobrine.argentum.launch.forge;

import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.KeptClasses;
import dev.denismasterherobrine.argentum.launch.scan.JarStamp;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.LoadingModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFile;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.forgespi.language.ModFileScanData;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Fills the class indexes from Forge's scan of the mods, or from what an earlier launch has kept of it: Forge is done long after the first classes load.
final class ForgeScans {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/index");
    private static final Map<String, Integer> FLAGS = Map.of(
            "Lnet/minecraftforge/api/distmarker/OnlyIn;", KeptClasses.ONLY_IN,
            "Lnet/minecraftforge/api/distmarker/OnlyIns;", KeptClasses.ONLY_IN,
            "Lnet/minecraftforge/registries/ObjectHolder;", KeptClasses.OBJECT_HOLDER,
            "Lnet/minecraftforge/eventbus/api/SubscribeEvent;", KeptClasses.SUBSCRIBER);

    // Classes with an object holder anywhere. Only complete for classes ClassHierarchy knows.
    static final Set<String> OBJECT_HOLDERS = ConcurrentHashMap.newKeySet();
    // The same for methods that listen to events.
    static final Set<String> SUBSCRIBERS = ConcurrentHashMap.newKeySet();

    private ForgeScans() {}

    static String index() throws InterruptedException {
        LoadingModList list = FMLLoader.getLoadingModList();
        for (int i = 0; list == null && i < 3000; i++) {
            Thread.sleep(10);
            list = FMLLoader.getLoadingModList();
        }
        if (list == null) {
            return null;
        }
        StartupTimeline.mark("index.start");
        Map<Long, KeptClasses.Jar> kept = KeptClasses.load();
        List<KeptClasses.Jar> all = new ArrayList<>();
        List<ModFile> waiting = new ArrayList<>();
        int classes = 0;
        // The kept ones first: nothing has to be waited for.
        for (ModFileInfo info : list.getModFiles()) {
            long identity = jarIdentity(info.getFile());
            KeptClasses.Jar known = identity == 0 ? null : kept.get(identity);
            if (known != null) {
                classes += index(known);
                all.add(known);
            } else {
                waiting.add(info.getFile());
            }
        }
        int reused = all.size();
        for (ModFile file : waiting) {
            try {
                ModFileScanData data = file.getScanResult();
                if (data != null) {
                    KeptClasses.Jar jar = jar(data, jarIdentity(file));
                    classes += index(jar);
                    all.add(jar);
                }
            } catch (Throwable t) {
                LOG.debug("Scan result unavailable for {} (its classes stay unindexed)", file.getFileName(), t);
            }
        }
        StartupTimeline.SCAN_CACHE_HITS.addAndGet(reused);
        StartupTimeline.SCAN_CACHE_MISSES.addAndGet(all.size() - reused);
        if (KeptClasses.enabled() && reused < all.size()) {
            StartupTimeline.onFinish(() -> KeptClasses.save(all));
        }
        return all.size() + " files, " + classes + " classes, " + (all.size() - reused) + " files from Forge's scan";
    }

    private static int index(KeptClasses.Jar jar) {
        for (KeptClasses.Entry c : jar.classes()) {
            if ((c.flags() & KeptClasses.OBJECT_HOLDER) != 0) {
                OBJECT_HOLDERS.add(c.name());
            }
            if ((c.flags() & KeptClasses.SUBSCRIBER) != 0) {
                SUBSCRIBERS.add(c.name());
            }
        }
        return KeptClasses.index(jar);
    }

    private static KeptClasses.Jar jar(ModFileScanData data, long identity) {
        Map<String, Integer> flags = new HashMap<>();
        for (ModFileScanData.AnnotationData annotation : data.getAnnotations()) {
            Integer flag = FLAGS.get(annotation.annotationType().getDescriptor());
            if (flag != null) {
                flags.merge(annotation.clazz().getInternalName(), flag, (a, b) -> a | b);
            }
        }
        List<KeptClasses.Entry> classes = new ArrayList<>();
        for (ModFileScanData.ClassData cls : data.getClasses()) {
            if (cls.clazz() != null) {
                String name = cls.clazz().getInternalName();
                String[] interfaces = cls.interfaces() == null ? new String[0] : cls.interfaces().stream().map(Type::getInternalName).toArray(String[]::new);
                classes.add(KeptClasses.Entry.of(name, cls.parent() == null ? null : cls.parent().getInternalName(), interfaces, flags.getOrDefault(name, 0)));
            }
        }
        return new KeptClasses.Jar(identity, classes);
    }

    private static long jarIdentity(ModFile file) {
        try {
            Path path = file.getFilePath();
            FileSystem fs = path.getFileSystem();
            if (fs == FileSystems.getDefault()) {
                BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
                if (!a.isRegularFile()) {
                    return 0;
                }
                long h = KeptClasses.mix(0x464F524745L, JarStamp.stablePath(path).hashCode());
                return KeptClasses.mix(KeptClasses.mix(h, a.size()), JarStamp.of(path, a));
            }
            // Nested in another jar: the file system stands for one file there. Which of several copies Forge picks varies, so not by its place.
            if ("jij".equals(fs.provider().getScheme())) {
                Path nested = (Path) fs.getClass().getMethod("getTarget").invoke(fs);
                return KeptClasses.mix(KeptClasses.mix(0x4E5354L, String.valueOf(nested.getFileName()).hashCode()), Files.size(nested));
            }
            return 0;
        } catch (Throwable t) {
            LOG.debug("No identity for {}", file.getFileName(), t);
            return 0;
        }
    }
}
