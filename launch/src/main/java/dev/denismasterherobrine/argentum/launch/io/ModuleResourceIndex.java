package dev.denismasterherobrine.argentum.launch.io;

import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.channels.Channels;
import java.nio.file.FileSystem;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSigner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.Manifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModuleResourceIndex {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/io");
    private static volatile boolean installed;

    private ModuleResourceIndex() {}

    public static synchronized void install(ClassLoader loader, boolean verify) {
        if (installed || loader == null) {
            return;
        }
        installed = true;
        try {
            Handles h = Handles.resolve(loader);
            if (h == null) {
                return;
            }
            Map<?, ?> roots = (Map<?, ?>) h.resolvedRoots.invoke(loader);
            List<Indexed> wrapped = new ArrayList<>();
            for (Object ref : roots.values()) {
                Object data = h.referenceJarGetter.invoke(ref);
                if (!(data instanceof SecureJar.ModuleDataProvider provider) || data instanceof Indexed) {
                    continue;
                }
                List<FileSystem> zips = h.plainZips(provider);
                if (zips == null) {
                    continue;
                }
                Indexed indexed = new Indexed(provider, zips, verify);
                Internals.setField(ref, h.referenceJar, indexed);
                wrapped.add(indexed);
            }
            if (wrapped.isEmpty()) {
                return;
            }
            Thread t = new Thread(() -> build(wrapped), "argentum-resource-index");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            LOG.warn("Module resource index disabled: loader internals do not match expectations", t);
        }
    }

    private static void build(List<Indexed> modules) {
        StartupTimeline.onFinish(DirectClassReads::startupOver);
        long start = System.nanoTime();
        AtomicLong entries = new AtomicLong();
        AtomicInteger failed = new AtomicInteger();
        modules.parallelStream().forEach(m -> {
            try {
                int[] index = m.read();
                entries.addAndGet(index.length);
                m.index = index;
            } catch (Throwable t) {
                failed.incrementAndGet();
            }
        });
        StartupTimeline.mark(String.format("resources.index (%d modules, %d paths, %d unreadable, %d ms)",
                modules.size() - failed.get(), entries.get(), failed.get(), (System.nanoTime() - start) / 1_000_000L));
    }

    static boolean simple(String name) {
        int len = name.length();
        if (len == 0 || name.charAt(0) == '/' || name.charAt(len - 1) == '/') {
            return false;
        }
        int segment = 0;
        for (int i = 0; i <= len; i++) {
            if (i == len || name.charAt(i) == '/') {
                int n = i - segment;
                if (n == 0 || (n == 1 && name.charAt(segment) == '.') || (n == 2 && name.charAt(segment) == '.' && name.charAt(segment + 1) == '.')) {
                    return false;
                }
                segment = i + 1;
            }
        }
        return true;
    }

    static final class Indexed implements SecureJar.ModuleDataProvider {
        private final SecureJar.ModuleDataProvider delegate;
        private final List<FileSystem> zips;
        private final boolean verify;
        volatile int[] index;
        private volatile DirectClassReads[] classes;

        Indexed(SecureJar.ModuleDataProvider delegate, List<FileSystem> zips, boolean verify) {
            this.delegate = delegate;
            this.zips = zips;
            this.verify = verify;
        }

        int[] read() throws IOException {
            DirectClassReads[] tables = new DirectClassReads[zips.size()];
            boolean all = true;
            for (int i = 0; i < tables.length; i++) {
                tables[i] = DirectClassReads.of(zips.get(i));
                all &= tables[i] != null;
            }
            if (all) {
                classes = tables;
            }
            List<String> names = new ArrayList<>(1024);
            for (FileSystem zip : zips) {
                read(zip, names);
            }
            int[] hashes = new int[names.size()];
            for (int i = 0; i < hashes.length; i++) {
                hashes[i] = names.get(i).hashCode();
            }
            Arrays.sort(hashes);
            return hashes;
        }

        private void read(FileSystem zip, List<String> names) throws IOException {
            Path root = zip.getPath("/");
            boolean packIndex = zips.size() == 1 && ModPackIndex.enabled();
            List<String> packFiles = packIndex ? new ArrayList<>() : null;
            boolean[] odd = new boolean[1];
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(root)) {
                        names.add(root.relativize(dir).toString());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = root.relativize(file).toString();
                    names.add(name);
                    if (packFiles != null && attrs.isRegularFile() && (name.startsWith("assets/") || name.startsWith("data/"))) {
                        if (simple(name)) {
                            packFiles.add(name);
                        } else {
                            odd[0] = true;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            if (packFiles != null) {
                ModPackIndex.prebuilt(zip, odd[0] ? null : packFiles);
            }
        }

        private boolean absent(String name) {
            int[] idx = index;
            if (idx == null || name == null || !simple(name) || Arrays.binarySearch(idx, name.hashCode()) >= 0) {
                return false;
            }
            if (verify && delegate.findFile(name).isPresent()) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: resource index of module {} says {} is absent, but it exists", delegate.name(), name);
                return false;
            }
            return true;
        }

        @Override
        public Optional<URI> findFile(String name) {
            return absent(name) ? Optional.empty() : delegate.findFile(name);
        }

        @Override
        public Optional<InputStream> open(String name) {
            DirectClassReads[] tables = classes;
            if (tables != null && name != null && name.endsWith(".class")) {
                for (DirectClassReads direct : tables) {
                    byte[] bytes = direct.read(name);
                    if (bytes != null) {
                        InputStream stream = new DirectClassReads.Bytes(bytes);
                        return verify ? verified(name, stream) : Optional.of(stream);
                    }
                    if (direct.has(name)) {
                        break;
                    }
                }
            }
            return openFromZip(name);
        }

        private Optional<InputStream> openFromZip(String name) {
            if (absent(name)) {
                return Optional.empty();
            }
            int[] idx = index;
            if (idx != null && name != null && zips.size() == 1 && simple(name)) {
                InputStream direct;
                try {
                    direct = Channels.newInputStream(Files.newByteChannel(zips.get(0).getPath(name), StandardOpenOption.READ));
                } catch (IOException | RuntimeException e) {
                    return delegate.open(name);
                }
                return verify ? verified(name, direct) : Optional.of(direct);
            }
            return delegate.open(name);
        }

        private Optional<InputStream> verified(String name, InputStream direct) {
            try (direct) {
                byte[] mine = direct.readAllBytes();
                Optional<InputStream> theirs = delegate.open(name);
                byte[] expected = theirs.isPresent() ? theirs.get().readAllBytes() : null;
                if (expected == null || !Arrays.equals(mine, expected)) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: direct read of {} in module {} differs from the jar's", name, delegate.name());
                    return expected == null ? Optional.empty() : Optional.of(new java.io.ByteArrayInputStream(expected));
                }
                return Optional.of(new java.io.ByteArrayInputStream(mine));
            } catch (IOException e) {
                return delegate.open(name);
            }
        }

        @Override
        public String name() {
            return delegate.name();
        }

        @Override
        public ModuleDescriptor descriptor() {
            return delegate.descriptor();
        }

        @Override
        public URI uri() {
            return delegate.uri();
        }

        @Override
        public Manifest getManifest() {
            return delegate.getManifest();
        }

        @Override
        public CodeSigner[] verifyAndGetSigners(String cname, byte[] bytes) {
            return delegate.verifyAndGetSigners(cname, bytes);
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }

    private record Handles(MethodHandle resolvedRoots, Field referenceJar, MethodHandle referenceJarGetter, Class<?> jarProviderClass, MethodHandle providerJar,
                           MethodHandle jarContents, MethodHandle jarFilesystem, MethodHandle nameOverrides,
                           MethodHandle pathFilter, MethodHandle basepaths, MethodHandle embedded, MethodHandle embeddedFs) {

        static Handles resolve(ClassLoader loader) throws Throwable {
            ClassLoader sjh = SecureJar.class.getClassLoader();
            Class<?> mcl = Class.forName("cpw.mods.cl.ModuleClassLoader", false, sjh);
            if (!mcl.isInstance(loader)) {
                LOG.info("Module resource index not installed: game class loader is {}", loader.getClass().getName());
                return null;
            }
            var lookup = Internals.lookup();
            Class<?> reference = Class.forName("cpw.mods.cl.JarModuleFinder$JarModuleReference", false, sjh);
            Field referenceJar = reference.getDeclaredField("jar");
            if (referenceJar.getType() != SecureJar.ModuleDataProvider.class) {
                throw new IllegalStateException("unexpected JarModuleReference.jar type " + referenceJar.getType());
            }
            Class<?> jar = Class.forName("cpw.mods.jarhandling.impl.Jar", false, sjh);
            Class<?> provider = Class.forName("cpw.mods.jarhandling.impl.Jar$JarModuleDataProvider", false, sjh);
            // Before SecureJarHandler 3 the jar itself has what is in its contents since.
            Class<?> contents = hasField(jar, "contents") ? Class.forName("cpw.mods.jarhandling.impl.JarContentsImpl", false, sjh) : jar;
            Class<?> ufs = Class.forName("cpw.mods.niofs.union.UnionFileSystem", false, sjh);
            Class<?> metadata = Class.forName("cpw.mods.niofs.union.UnionFileSystem$EmbeddedFileSystemMetadata", false, sjh);
            return new Handles(
                    lookup.findGetter(mcl, "resolvedRoots", Map.class),
                    referenceJar,
                    lookup.unreflectGetter(referenceJar),
                    provider,
                    lookup.findGetter(provider, "jar", jar),
                    contents == jar ? MethodHandles.identity(jar) : lookup.findGetter(jar, "contents", contents),
                    lookup.findGetter(jar, "filesystem", ufs),
                    lookup.findGetter(contents, "nameOverrides", Map.class),
                    Internals.getter(ufs, "pathFilter"),
                    lookup.findGetter(ufs, "basepaths", List.class),
                    lookup.findGetter(ufs, "embeddedFileSystems", Map.class),
                    lookup.findGetter(metadata, "fs", FileSystem.class));
        }

        private static boolean hasField(Class<?> type, String name) {
            for (Field f : type.getDeclaredFields()) {
                if (f.getName().equals(name)) {
                    return true;
                }
            }
            return false;
        }

        List<FileSystem> plainZips(SecureJar.ModuleDataProvider data) throws Throwable {
            if (data.getClass() != jarProviderClass) {
                return null;
            }
            Object jar = providerJar.invoke(data);
            Map<?, ?> overrides = (Map<?, ?>) nameOverrides.invoke(jarContents.invoke(jar));
            if (overrides != null && !overrides.isEmpty()) {
                return null;
            }
            Object fs = jarFilesystem.invoke(jar);
            if (pathFilter.invoke(fs) != null) {
                return null;
            }
            List<?> bases = (List<?>) basepaths.invoke(fs);
            Map<?, ?> embeddedMap = (Map<?, ?>) embedded.invoke(fs);
            if (bases.isEmpty() || bases.size() != embeddedMap.size()) {
                return null;
            }
            List<FileSystem> zips = new ArrayList<>(bases.size());
            for (Object base : bases) {
                Object meta = embeddedMap.get(base);
                FileSystem zip = meta == null ? null : (FileSystem) embeddedFs.invoke(meta);
                if (zip == null || !zip.getClass().getName().equals("jdk.nio.zipfs.ZipFileSystem")) {
                    return null;
                }
                zips.add(zip);
            }
            return zips;
        }
    }
}
