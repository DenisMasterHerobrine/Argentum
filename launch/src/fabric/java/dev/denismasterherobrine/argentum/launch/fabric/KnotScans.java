package dev.denismasterherobrine.argentum.launch.fabric;

import dev.denismasterherobrine.argentum.launch.Threads;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.KeptClasses;
import dev.denismasterherobrine.argentum.launch.scan.JarStamp;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.ModContainerImpl;
import org.objectweb.asm.ClassReader;

// Fabric Loader does not scan classes: what each class of the game and the mods extends is read here.
final class KnotScans {
    private KnotScans() {}

    static String index() throws Exception {
        StartupTimeline.mark("index.start");
        Map<Long, KeptClasses.Jar> kept = KeptClasses.load();
        List<CompletableFuture<KeptClasses.Jar>> jars = new ArrayList<>();
        int reused = 0;
        for (Path path : jars()) {
            long identity = identity(path);
            KeptClasses.Jar known = identity == 0 ? null : kept.get(identity);
            if (known != null) {
                reused++;
                jars.add(CompletableFuture.completedFuture(known));
            } else {
                jars.add(CompletableFuture.supplyAsync(() -> read(path, identity), Threads.pool()));
            }
        }
        List<KeptClasses.Jar> all = new ArrayList<>(jars.size());
        int classes = 0;
        for (CompletableFuture<KeptClasses.Jar> future : jars) {
            KeptClasses.Jar jar = future.join();
            all.add(jar);
            classes += KeptClasses.index(jar);
        }
        StartupTimeline.SCAN_CACHE_HITS.addAndGet(reused);
        StartupTimeline.SCAN_CACHE_MISSES.addAndGet(all.size() - reused);
        if (KeptClasses.enabled() && reused < all.size()) {
            StartupTimeline.onFinish(() -> KeptClasses.save(all));
        }
        return all.size() + " jars, " + classes + " classes, " + (all.size() - reused) + " jars read";
    }

    private static Set<Path> jars() {
        Set<Path> paths = new LinkedHashSet<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            if (mod instanceof ModContainerImpl container && !mod.getMetadata().getId().equals("java")) {
                paths.addAll(container.getCodeSourcePaths());
            }
        }
        return paths;
    }

    private static long identity(Path path) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                return 0;
            }
            long h = KeptClasses.mix(0x4B4E4F54L, JarStamp.stablePath(path).hashCode());
            h = KeptClasses.mix(KeptClasses.mix(h, attributes.size()), JarStamp.of(path, attributes));
            return h == 0 ? 1 : h;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static KeptClasses.Jar read(Path path, long identity) {
        List<KeptClasses.Entry> classes = new ArrayList<>();
        try {
            if (Files.isDirectory(path)) {
                List<Path> files;
                try (Stream<Path> walk = Files.walk(path)) {
                    files = walk.filter(p -> p.toString().endsWith(".class")).toList();
                }
                for (Path file : files) {
                    add(classes, Files.readAllBytes(file));
                }
            } else {
                try (ZipFile zip = new ZipFile(path.toFile())) {
                    for (ZipEntry entry : Collections.list(zip.entries())) {
                        String name = entry.getName();
                        if (name.endsWith(".class") && !name.startsWith("META-INF/") && !name.endsWith("-info.class")) {
                            try (InputStream in = zip.getInputStream(entry)) {
                                add(classes, in.readAllBytes());
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            // An index with a hole must not be used: the cache would miss a changed hierarchy.
            throw new IllegalStateException("cannot read the classes of " + path, e);
        }
        return new KeptClasses.Jar(identity, classes);
    }

    private static void add(List<KeptClasses.Entry> classes, byte[] bytes) {
        ClassReader reader;
        try {
            reader = new ClassReader(bytes);
        } catch (RuntimeException e) {
            return; // not a class the game could load either
        }
        // Nothing on Fabric is annotated for one side the way NeoForge's dist cleaner wants it.
        classes.add(KeptClasses.Entry.of(reader.getClassName(), reader.getSuperName(), reader.getInterfaces(), 0));
    }
}
