package dev.denismasterherobrine.argentum.launch.io;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystem;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ZipFsTuner {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/io");
    private static final String ZIPFS_CLASS = "jdk.nio.zipfs.ZipFileSystem";

    private static final Set<Object> TUNED = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Object> TUNED_UNIONS = Collections.newSetFromMap(new WeakHashMap<>());
    private static volatile boolean broken;
    private static volatile Handles handles;

    private record Handles(Map<?, ?> fileSystems, MethodHandle embedded, MethodHandle metadataFs,
                           MethodHandle channelGetter, VarHandle noExtt, VarHandle channel) {}

    private ZipFsTuner() {}

    public static void tuneAll() {
        if (!LaunchConfig.get().zipTuning || broken) {
            return;
        }
        Handles h = handles();
        if (h == null) {
            return;
        }
        List<Object> filesystems;
        synchronized (h.fileSystems()) {
            filesystems = new ArrayList<>(h.fileSystems().values());
        }
        for (Object ufs : filesystems) {
            synchronized (TUNED_UNIONS) {
                if (TUNED_UNIONS.contains(ufs)) {
                    continue;
                }
            }
            if (tuneUnion(h, ufs)) {
                synchronized (TUNED_UNIONS) {
                    TUNED_UNIONS.add(ufs);
                }
            }
        }
    }

    public static void tune(FileSystem unionFileSystem) {
        if (!LaunchConfig.get().zipTuning || broken || unionFileSystem == null) {
            return;
        }
        Handles h = handles();
        if (h != null && unionFileSystem.provider().getScheme().equals("union")) {
            synchronized (TUNED_UNIONS) {
                if (TUNED_UNIONS.contains(unionFileSystem)) {
                    return;
                }
            }
            if (tuneUnion(h, unionFileSystem)) {
                synchronized (TUNED_UNIONS) {
                    TUNED_UNIONS.add(unionFileSystem);
                }
            }
        }
    }

    public static List<java.nio.file.Path> allJarPaths() {
        Handles h = handles();
        List<java.nio.file.Path> out = new ArrayList<>();
        if (h == null) {
            return out;
        }
        List<Object> filesystems;
        synchronized (h.fileSystems()) {
            filesystems = new ArrayList<>(h.fileSystems().values());
        }
        for (Object ufs : filesystems) {
            try {
                for (Object key : ((Map<?, ?>) h.embedded().invoke(ufs)).keySet()) {
                    if (key instanceof java.nio.file.Path p) {
                        out.add(p);
                    }
                }
            } catch (Throwable t) {
                return out;
            }
        }
        return out;
    }

    private static boolean tuneUnion(Handles h, Object ufs) {
        try {
            Map<?, ?> embedded = (Map<?, ?>) h.embedded().invoke(ufs);
            for (Object metadata : embedded.values()) {
                Object fs = h.metadataFs().invoke(metadata);
                if (fs != null && fs.getClass().getName().equals(ZIPFS_CLASS)) {
                    tuneZip(h, fs);
                }
            }
            return true;
        } catch (Throwable t) {
            disable("could not tune " + ufs, t);
            return false;
        }
    }

    private static void tuneZip(Handles h, Object zipfs) throws Throwable {
        synchronized (TUNED) {
            if (!TUNED.add(zipfs)) {
                return;
            }
        }
        h.noExtt().set(zipfs, true);
        Object ch = h.channelGetter().invoke(zipfs);
        if (ch instanceof FileChannel fc && !(ch instanceof MappedReadChannel) && fc.isOpen()) {
            MappedReadChannel mapped = MappedReadChannel.tryMap(fc);
            if (mapped != null) {
                h.channel().set(zipfs, (SeekableByteChannel) mapped);
                StartupTimeline.ZIP_MAPPED.incrementAndGet();
            }
        }
        StartupTimeline.ZIP_TUNED.incrementAndGet();
    }

    static SeekableByteChannel channel(FileSystem zip) {
        Handles h = LaunchConfig.get().zipTuning && !broken ? handles() : null;
        if (h == null || !zip.getClass().getName().equals(ZIPFS_CLASS)) {
            return null;
        }
        try {
            return (SeekableByteChannel) h.channelGetter().invoke(zip);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Handles handles() {
        Handles h = handles;
        if (h != null || broken) {
            return h;
        }
        synchronized (ZipFsTuner.class) {
            if (handles != null || broken) {
                return handles;
            }
            try {
                if (!Internals.available()) {
                    throw new IllegalStateException("loader internals unavailable", Internals.initFailure());
                }
                MethodHandles.Lookup lookup = Internals.lookup();
                FileSystemProvider provider = FileSystemProvider.installedProviders().stream()
                        .filter(p -> "union".equals(p.getScheme()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("no union file system provider"));
                Map<?, ?> fileSystems = (Map<?, ?>) lookup.findGetter(provider.getClass(), "fileSystems", Map.class).invoke(provider);
                ClassLoader sjh = provider.getClass().getClassLoader();
                Class<?> ufsClass = Class.forName("cpw.mods.niofs.union.UnionFileSystem", false, sjh);
                MethodHandle embedded = lookup.findGetter(ufsClass, "embeddedFileSystems", Map.class);
                Class<?> metadataClass = Class.forName("cpw.mods.niofs.union.UnionFileSystem$EmbeddedFileSystemMetadata", false, sjh);
                MethodHandle metadataFs = lookup.findGetter(metadataClass, "fs", FileSystem.class);
                Class<?> zipfsClass = zipFsClass();
                VarHandle noExtt = lookup.findVarHandle(zipfsClass, "noExtt", boolean.class);
                VarHandle channel = lookup.findVarHandle(zipfsClass, "ch", SeekableByteChannel.class);
                MethodHandle channelGetter = lookup.findGetter(zipfsClass, "ch", SeekableByteChannel.class);
                handles = new Handles(fileSystems, embedded, metadataFs, channelGetter, noExtt, channel);
                return handles;
            } catch (Throwable t) {
                disable("loader or JDK internals do not match expectations", t);
                return null;
            }
        }
    }

    private static Class<?> zipFsClass() throws ClassNotFoundException {
        for (FileSystemProvider p : FileSystemProvider.installedProviders()) {
            if ("jar".equals(p.getScheme())) {
                return Class.forName(ZIPFS_CLASS, false, p.getClass().getClassLoader());
            }
        }
        throw new ClassNotFoundException(ZIPFS_CLASS);
    }

    private static void disable(String why, Throwable t) {
        if (!broken) {
            broken = true;
            LOG.warn("Zip file system tuning disabled: {}", why, t);
        }
    }
}
