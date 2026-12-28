package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.fml.util.PathPrettyPrinting;
import net.neoforged.jarjar.selection.JarSelector;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FastNestedJars implements IDependencyLocator {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final String FOLDER = "META-INF/jarjar/";
    private static final ModFileDiscoveryAttributes NO_ATTRIBUTES = ModFileDiscoveryAttributes.DEFAULT;

    private final JarInJarDependencyLocator original;
    private final ExtractedJars extracted = new ExtractedJars();

    private FastNestedJars(JarInJarDependencyLocator original) {
        this.original = original;
    }

    static void install(IDiscoveryPipeline pipeline) {
        LaunchConfig config = LaunchConfig.get();
        if (!config.feature("parallel_jar_in_jar") || !config.scanCache || !Internals.available()) {
            return;
        }
        try {
            MethodHandles.Lookup lookup = Internals.lookup();
            Class<?> pipelineClass = pipeline.getClass();
            if (!pipelineClass.getName().equals("net.neoforged.fml.loading.moddiscovery.ModDiscoverer$DiscoveryPipeline")) {
                throw new IllegalStateException("unexpected pipeline " + pipelineClass.getName());
            }
            Class<?> discovererClass = pipelineClass.getEnclosingClass();
            Object discoverer = lookup.findGetter(pipelineClass, "this$0", discovererClass).invoke(pipeline);
            List<?> locators = (List<?>) lookup.findGetter(discovererClass, "dependencyLocators", List.class).invoke(discoverer);
            Object[] slots = Internals.slotsOf(locators);
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] != null && slots[i].getClass() == JarInJarDependencyLocator.class) {
                    slots[i] = new FastNestedJars((JarInJarDependencyLocator) slots[i]);
                }
            }
        } catch (Throwable t) {
            LOG.info("Jars nested in mods are opened by FML ({})", t.toString());
        }
    }

    private static final class GiveUp extends RuntimeException {
        GiveUp(String message, Throwable cause) {
            super(message, cause, false, false);
        }
    }

    private record Nested(IModFile outer, String path) {}

    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        long start = System.nanoTime();
        Map<Nested, IModFile> read = new HashMap<>();
        List<IModFile> selected;
        try {
            extracted.load();
            Map<Path, Map<String, Opened>> ahead = openAhead(loadedMods);
            selected = JarSelector.detectAndSelect(loadedMods, FastNestedJars::resource,
                    (file, path) -> Optional.ofNullable(read.computeIfAbsent(new Nested(file, path), n -> read(n, ahead, pipeline))),
                    FastNestedJars::identify, failures -> new GiveUp("dependencies could not be selected", null));
        } catch (RuntimeException | LinkageError e) {
            LOG.info("Jars nested in mods are opened by FML ({})", e.toString());
            read.values().forEach(FastNestedJars::close);
            PreparedModFiles.clear();
            original.scanMods(loadedMods, pipeline);
            return;
        }
        Set<IModFile> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (IModFile file : selected) {
            for (IModFile f = file; f != null; f = f.getDiscoveryAttributes().parent()) {
                used.add(f);
            }
            if (!pipeline.addModFile(file)) {
                close(file);
            }
        }
        int closed = 0;
        for (IModFile file : read.values()) {
            if (file != null && !used.contains(file)) {
                close(file);
                closed++;
            }
        }
        PreparedModFiles.clear();
        extracted.save();
        StartupTimeline.mark(String.format(Locale.ROOT, "discovery.jar_in_jar (%d selected, %d copies closed, %d ms)",
                selected.size(), closed, (System.nanoTime() - start) / 1_000_000));
    }

    private record Opened(Path file, JarFileContents contents) {}

    private Map<Path, Map<String, Opened>> openAhead(List<IModFile> loadedMods) {
        Map<Path, Map<String, Opened>> opened = new ConcurrentHashMap<>();
        List<CompletableFuture<Void>> tasks = new ArrayList<>();
        for (IModFile mod : loadedMods) {
            if (mod.getContents() instanceof JarFileContents jar) {
                tasks.add(CompletableFuture.runAsync(() -> openNested(jar.getPrimaryPath(), opened), EarlyOpener.pool()));
            }
        }
        tasks.forEach(CompletableFuture::join);
        return opened;
    }

    private void openNested(Path outer, Map<Path, Map<String, Opened>> opened) {
        Map<String, Opened> mine = new ConcurrentHashMap<>();
        if (opened.putIfAbsent(outer, mine) != null) {
            return;
        }
        try (ZipFile zip = new ZipFile(outer.toFile())) {
            if (zip.getEntry(FOLDER + "metadata.json") == null) {
                return;
            }
            List<ZipEntry> entries = zip.stream().filter(e -> !e.isDirectory() && e.getName().startsWith(FOLDER) && e.getName().endsWith(".jar"))
                    .collect(Collectors.toList());
            for (ZipEntry entry : entries) {
                Path file = extracted.fileFor(zip, entry);
                JarFileContents contents = new JarFileContents(file);
                mine.put(entry.getName(), new Opened(file, contents));
                CachedFmlModFile mod = CachedFmlModFile.create(null, contents, NO_ATTRIBUTES);
                if (mod != null) {
                    PreparedModFiles.put(contents, mod);
                }
                openNested(file, opened);
            }
        } catch (IOException | RuntimeException e) {
            // opened again below, one by one; a problem is reported there
        }
    }

    private IModFile read(Nested nested, Map<Path, Map<String, Opened>> ahead, IDiscoveryPipeline pipeline) {
        IModFile outer = nested.outer();
        Path outerPath = outer.getFilePath();
        String path = nested.path();
        Opened opened = null;
        Map<String, Opened> known = ahead.get(outerPath);
        if (known != null) {
            opened = known.remove(path);
        }
        try {
            if (opened == null) {
                try (ZipFile zip = new ZipFile(outerPath.toFile())) {
                    ZipEntry entry = zip.getEntry(path);
                    if (entry == null) {
                        throw new GiveUp(outerPath.getFileName() + " has no " + path, null);
                    }
                    Path file = extracted.fileFor(zip, entry);
                    opened = new Opened(file, new JarFileContents(file));
                }
            }
        } catch (IOException | UnsupportedOperationException e) {
            throw new GiveUp("could not open " + path + " of " + outerPath.getFileName(), e);
        }
        PathPrettyPrinting.addSubstitution(opened.file(),
                PathPrettyPrinting.prettyPrint(outerPath) + " > " + path.substring(path.lastIndexOf('/') + 1), "");
        return pipeline.readModFile(opened.contents(), NO_ATTRIBUTES.withParent(outer));
    }

    private static Optional<InputStream> resource(IModFile file, String path) {
        try {
            return Optional.ofNullable(file.getContents().openFile(path));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // As in FML's locator.
    private static String identify(IModFile file) {
        if (file.getModFileInfo() == null) {
            return file.getFileName();
        }
        return file.getModInfos().isEmpty() ? "library:" + file.getId()
                : file.getModInfos().stream().map(IModInfo::getModId).collect(Collectors.joining());
    }

    private static void close(IModFile file) {
        if (file instanceof ModFile mod) {
            mod.close();
        }
    }

    @Override
    public int getPriority() {
        return original.getPriority();
    }

    @Override
    public String toString() {
        // Printed as the "locator" of every mod file found here.
        return original.toString();
    }
}
