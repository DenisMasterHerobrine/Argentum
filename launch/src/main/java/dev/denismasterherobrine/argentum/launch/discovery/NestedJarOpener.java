package dev.denismasterherobrine.argentum.launch.discovery;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.scan.PreparedToml;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.spi.FileSystemProvider;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.neoforged.jarjar.metadata.ContainedJarMetadata;
import net.neoforged.jarjar.metadata.Metadata;
import net.neoforged.jarjar.metadata.MetadataIOHandler;
import net.neoforged.neoforgespi.locating.IModFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class NestedJarOpener {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final String METADATA = "META-INF/jarjar/metadata.json";
    private static final String PATH_FILE_SYSTEM = "net.neoforged.jarjar.nio.pathfs.PathFileSystem";

    static final class Nested {
        final CompletableFuture<LockFreeJarContents.Opened> opened;
        volatile IModFile modFile;
        private boolean registered;

        Nested(CompletableFuture<LockFreeJarContents.Opened> opened) {
            this.opened = opened;
        }

        synchronized LockFreeJarContents.Opened take() {
            LockFreeJarContents.Opened o = opened.join();
            if (o != null && !registered) {
                registered = true;
                LockFreeJarContents.register(o);
            }
            return o;
        }

        synchronized void close() {
            opened.thenAccept(o -> {
                if (o == null) {
                    return;
                }
                if (registered) {
                    LockFreeJarContents.unregister(o);
                }
                LockFreeJarContents.closeUnregistered(o.unionFileSystem());
            });
        }
    }

    private record Key(FileSystem outer, String entry) {}

    private record Handles(Object registry, Class<?> pathFs, MethodHandle innerSystem, MethodHandle innerTarget, MethodHandle lazyLock,
                           MethodHandle lazyValue, MethodHandle lazySetValue, MethodHandle lazyInitialized, MethodHandle lazySetInitialized) {}

    private static final Map<Key, Nested> NESTED = new ConcurrentHashMap<>();
    private static final Set<FileSystem> LISTED = ConcurrentHashMap.newKeySet();
    private static volatile Handles handles;
    private static volatile boolean broken;

    private NestedJarOpener() {}

    static boolean available() {
        LaunchConfig config = LaunchConfig.get();
        if (broken || config.disabled || !config.feature("parallel_jar_in_jar") || !LockFreeJarContents.available()) {
            return false;
        }
        if (handles != null) {
            return true;
        }
        synchronized (NestedJarOpener.class) {
            if (handles == null && !broken) {
                try {
                    handles = probe();
                } catch (Throwable t) {
                    broken = true;
                    LOG.info("Jars in jars are opened by FML (its file systems differ): {}", t.toString());
                }
            }
        }
        return handles != null;
    }

    private static Handles probe() throws Throwable {
        FileSystemProvider jij = null;
        for (FileSystemProvider p : FileSystemProvider.installedProviders()) {
            if ("jij".equals(p.getScheme())) {
                jij = p;
            }
        }
        if (jij == null) {
            throw new IllegalStateException("no jij file system provider");
        }
        MethodHandles.Lookup lookup = Internals.lookup();
        ClassLoader cl = jij.getClass().getClassLoader();
        Class<?> providerClass = Class.forName("net.neoforged.jarjar.nio.pathfs.PathFileSystemProvider", false, cl);
        Class<?> pathFs = Class.forName(PATH_FILE_SYSTEM, false, cl);
        Class<?> lazy = Class.forName("net.neoforged.jarjar.nio.util.Lazy", false, cl);
        return new Handles(lookup.findGetter(providerClass, "fileSystems", Map.class).invoke(jij), pathFs,
                lookup.findGetter(pathFs, "innerSystem", lazy), lookup.findGetter(pathFs, "innerFSTarget", lazy),
                lookup.findGetter(lazy, "lock", Object.class), lookup.findGetter(lazy, "value", Object.class),
                lookup.findSetter(lazy, "value", Object.class), lookup.findGetter(lazy, "initialized", Boolean.class),
                lookup.findSetter(lazy, "initialized", Boolean.class));
    }

    static void openAll(FileSystem jar) {
        if (!available() || !jar.provider().getScheme().equals("union") || !LISTED.add(jar)) {
            return;
        }
        try {
            Path metadata = jar.getPath(METADATA);
            if (!Files.exists(metadata)) {
                return;
            }
            Metadata parsed;
            try (InputStream in = Files.newInputStream(metadata)) {
                parsed = MetadataIOHandler.fromStream(in).orElse(null);
            }
            if (parsed == null) {
                return;
            }
            for (ContainedJarMetadata contained : parsed.jars()) {
                open(jar, jar.getPath(contained.path()));
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Could not read the jars nested in {}", jar, e);
        }
    }

    private static void open(FileSystem jar, Path entry) {
        CompletableFuture<LockFreeJarContents.Opened> future = new CompletableFuture<>();
        if (NESTED.putIfAbsent(new Key(jar, entry.toAbsolutePath().normalize().toString()), new Nested(future)) != null) {
            return;
        }
        dev.denismasterherobrine.argentum.launch.Threads.pool().execute(() -> {
            LockFreeJarContents.Opened opened = null;
            try {
                opened = openNested(entry);
            } catch (Throwable t) {
                // FML opens it again and reports the problem
            }
            future.complete(opened);
            if (opened != null) {
                openAll(opened.unionFileSystem());
                PreparedToml.prepare(opened.unionFileSystem());
            }
        });
    }

    private static LockFreeJarContents.Opened openNested(Path entry) throws Throwable {
        if (!Files.exists(entry)) {
            return null;
        }
        Handles h = handles;
        URI uri = new URI("jij:" + entry.toAbsolutePath().toUri().getRawSchemeSpecificPart()).normalize();
        FileSystem layered;
        synchronized (h.registry()) {
            layered = FileSystems.newFileSystem(uri, Map.of("packagePath", entry));
        }
        Path root = layered.getPath("/");
        LockFreeJarContents.Opened opened = LockFreeJarContents.open(root, LockFreeJarContents.reserveKey(root));
        if (layered.getClass() == h.pathFs()) {
            forget(h, h.innerTarget().invoke(layered), false);
            forget(h, h.innerSystem().invoke(layered), true);
        }
        return opened;
    }

    private static void forget(Handles h, Object lazy, boolean zipFileSystem) throws Throwable {
        synchronized (h.lazyLock().invoke(lazy)) {
            if (!Boolean.TRUE.equals(h.lazyInitialized().invoke(lazy))) {
                return;
            }
            Object value = h.lazyValue().invoke(lazy);
            if (zipFileSystem) {
                if (!(value instanceof FileSystem fs) || !fs.provider().getScheme().equals("jar")) {
                    return;
                }
                fs.close();
            }
            h.lazySetValue().invoke(lazy, (Object) null);
            h.lazySetInitialized().invoke(lazy, Boolean.FALSE);
        }
    }

    static Nested find(Path entry) {
        return NESTED.get(new Key(entry.getFileSystem(), entry.toAbsolutePath().normalize().toString()));
    }

    static int closeUnused(Set<IModFile> used) {
        int closed = 0;
        for (Map.Entry<Key, Nested> e : List.copyOf(NESTED.entrySet())) {
            Nested n = e.getValue();
            NESTED.remove(e.getKey());
            if (n.modFile == null || !used.contains(n.modFile)) {
                n.close();
                closed++;
            }
        }
        return closed;
    }

    static void discard(FileSystem outer) {
        for (Map.Entry<Key, Nested> e : List.copyOf(NESTED.entrySet())) {
            if (e.getKey().outer() == outer && NESTED.remove(e.getKey()) != null) {
                e.getValue().opened.thenAccept(o -> {
                    if (o != null) {
                        discard(o.unionFileSystem());
                    }
                });
                e.getValue().close();
            }
        }
    }
}
