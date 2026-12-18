package dev.denismasterherobrine.argentum.launch.discovery;

import cpw.mods.jarhandling.JarContents;
import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.spi.FileSystemProvider;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.jar.Manifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LockFreeJarContents {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final Set<String> JAR_CONTENTS_FIELDS = Set.of("filesystem", "signingData", "manifest", "nameOverrides", "packages", "providers");

    private static volatile Handles handles;
    private static volatile boolean broken;

    private record Handles(Object provider, MethodHandle makeKey, MethodHandle ufsNew, Map<String, Object> registry, Class<?> implClass,
                           VarHandle filesystem, VarHandle signingData, VarHandle manifest, VarHandle nameOverrides, MethodHandle signingDataNew,
                           MethodHandle readManifest, MethodHandle readMultiRelease, MethodHandle getKey, MethodHandle embedded,
                           MethodHandle embeddedFs, MethodHandle contentsFs) {}

    record Opened(Path path, JarContents contents, FileSystem unionFileSystem, String key) {}

    private LockFreeJarContents() {}

    static boolean available() {
        if (broken) {
            return false;
        }
        if (handles != null) {
            return true;
        }
        synchronized (LockFreeJarContents.class) {
            if (handles == null && !broken) {
                try {
                    handles = probe();
                } catch (Throwable t) {
                    broken = true;
                    LOG.info("Lock-free jar opening unavailable (SecureJarHandler internals differ): {}", t.toString());
                }
            }
        }
        return handles != null;
    }

    private static Handles probe() throws Throwable {
        MethodHandles.Lookup lookup = Internals.lookup();
        ClassLoader sjh = JarContents.class.getClassLoader();
        Class<?> providerClass = Class.forName("cpw.mods.niofs.union.UnionFileSystemProvider", false, sjh);
        Class<?> ufsClass = Class.forName("cpw.mods.niofs.union.UnionFileSystem", false, sjh);
        Class<?> filterClass = Class.forName("cpw.mods.niofs.union.UnionPathFilter", false, sjh);
        Class<?> implClass = Class.forName("cpw.mods.jarhandling.impl.JarContentsImpl", false, sjh);
        Class<?> signingClass = Class.forName("cpw.mods.jarhandling.impl.JarSigningData", false, sjh);
        Object provider = null;
        for (FileSystemProvider p : FileSystemProvider.installedProviders()) {
            if (providerClass.isInstance(p) && "union".equals(p.getScheme())) {
                provider = p;
            }
        }
        if (provider == null) {
            throw new IllegalStateException("no union file system provider");
        }
        Set<String> fields = Internals.instanceFieldNames(implClass);
        if (!fields.equals(JAR_CONTENTS_FIELDS)) {
            throw new IllegalStateException("JarContentsImpl fields " + fields);
        }
        Class<?> metadata = Class.forName("cpw.mods.niofs.union.UnionFileSystem$EmbeddedFileSystemMetadata", false, sjh);
        @SuppressWarnings("unchecked")
        Map<String, Object> registry = (Map<String, Object>) lookup.findGetter(providerClass, "fileSystems", Map.class).invoke(provider);
        return new Handles(provider,
                lookup.findVirtual(providerClass, "makeKey", MethodType.methodType(String.class, Path.class)),
                lookup.findConstructor(ufsClass, MethodType.methodType(void.class, providerClass, filterClass, String.class, Path[].class)),
                registry,
                implClass,
                lookup.findVarHandle(implClass, "filesystem", ufsClass),
                lookup.findVarHandle(implClass, "signingData", signingClass),
                lookup.findVarHandle(implClass, "manifest", Manifest.class),
                lookup.findVarHandle(implClass, "nameOverrides", Map.class),
                lookup.findConstructor(signingClass, MethodType.methodType(void.class)),
                lookup.findVirtual(implClass, "readManifestAndSigningData", MethodType.methodType(Manifest.class, Supplier.class, Path[].class)),
                lookup.findVirtual(implClass, "readMultiReleaseInfo", MethodType.methodType(Map.class)),
                lookup.findVirtual(ufsClass, "getKey", MethodType.methodType(String.class)),
                lookup.findGetter(ufsClass, "embeddedFileSystems", Map.class),
                lookup.findVirtual(metadata, "fs", MethodType.methodType(FileSystem.class)),
                lookup.findGetter(implClass, "filesystem", ufsClass));
    }

    static String reserveKey(Path path) throws Throwable {
        return (String) handles.makeKey().invoke(handles.provider(), path);
    }

    static Opened open(Path path, String key) throws Throwable {
        Handles h = handles;
        Path[] valid = Files.exists(path) ? new Path[] {path} : new Path[0];
        if (valid.length == 0) {
            throw new java.io.UncheckedIOException(new java.io.IOException("Invalid paths argument, contained no existing paths: [" + path + "]"));
        }
        Path[] normalized = {path.toAbsolutePath().normalize()};
        Object ufs = h.ufsNew().invoke(h.provider(), null, key, normalized);
        Object contents;
        try {
            contents = Internals.allocateInstance(h.implClass());
            h.filesystem().set(contents, ufs);
            h.signingData().set(contents, h.signingDataNew().invoke());
            Supplier<Manifest> defaultManifest = Manifest::new;
            Manifest manifest = (Manifest) h.readManifest().invoke(contents, defaultManifest, valid);
            h.manifest().set(contents, manifest);
            h.nameOverrides().set(contents, h.readMultiRelease().invoke(contents));
        } catch (Throwable t) {
            closeUnregistered((FileSystem) ufs);
            throw t;
        }
        FileSystem fs = (FileSystem) ufs;
        dev.denismasterherobrine.argentum.launch.io.ZipFsTuner.tune(fs);
        return new Opened(path, (JarContents) contents, fs, key);
    }

    public static FileSystem fileSystemOf(JarContents contents) {
        if (!available() || !handles.implClass().isInstance(contents)) {
            return null;
        }
        try {
            return (FileSystem) handles.contentsFs().invoke(contents);
        } catch (Throwable t) {
            return null;
        }
    }

    static void register(Opened opened) {
        Map<String, Object> registry = handles.registry();
        synchronized (registry) {
            registry.put(opened.key(), opened.unionFileSystem());
        }
    }

    static void unregister(Opened opened) {
        Map<String, Object> registry = handles.registry();
        synchronized (registry) {
            registry.remove(opened.key(), opened.unionFileSystem());
        }
    }

    static void closeUnregistered(FileSystem ufs) {
        try {
            for (Object metadata : ((Map<?, ?>) handles.embedded().invoke(ufs)).values()) {
                ((FileSystem) handles.embeddedFs().invoke(metadata)).close();
            }
        } catch (Throwable t) {
            LOG.debug("Could not close an unused jar", t);
        }
    }
}
