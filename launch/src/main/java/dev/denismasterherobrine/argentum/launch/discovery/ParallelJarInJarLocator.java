package dev.denismasterherobrine.argentum.launch.discovery;

import cpw.mods.jarhandling.JarContents;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

final class ParallelJarInJarLocator extends JarInJarDependencyLocator {
    private final JarInJarDependencyLocator original;

    ParallelJarInJarLocator(JarInJarDependencyLocator original) {
        this.original = original;
    }

    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        long start = System.nanoTime();
        for (IModFile file : loadedMods) {
            try {
                NestedJarOpener.openAll(file.getSecureJar().getRootPath().getFileSystem());
            } catch (RuntimeException e) {
                // not a jar (a virtual one another mod adds): left to FML
            }
        }
        Set<IModFile> used = Collections.newSetFromMap(new IdentityHashMap<>());
        int closed = 0;
        try {
            super.scanMods(loadedMods, new Recording(pipeline, used));
        } finally {
            closed = NestedJarOpener.closeUnused(used);
        }
        StartupTimeline.mark(String.format(Locale.ROOT, "discovery.jar_in_jar (%d selected, %d copies closed, %d ms)",
                used.size(), closed, (System.nanoTime() - start) / 1_000_000));
    }

    @Override
    protected Optional<IModFile> loadModFileFrom(IModFile file, Path path, IDiscoveryPipeline pipeline) {
        NestedJarOpener.Nested nested = NestedJarOpener.find(file.findResource(path.toString()));
        if (nested != null) {
            IModFile known = nested.modFile;
            if (known != null && known.getDiscoveryAttributes().parent() == file) {
                return Optional.of(known);
            }
            LockFreeJarContents.Opened opened = nested.take();
            if (opened != null && known == null) {
                try {
                    IModFile read = pipeline.readModFile(opened.contents(), ModFileDiscoveryAttributes.DEFAULT.withParent(file));
                    nested.modFile = read;
                    return Optional.ofNullable(read);
                } catch (Exception e) {
                    // FML opens it itself and reports the problem.
                }
            }
        }
        return super.loadModFileFrom(file, path, pipeline);
    }

    @Override
    public int getPriority() {
        return original.getPriority();
    }

    @Override
    public String toString() {
        return original.toString();
    }

    private record Recording(IDiscoveryPipeline delegate, Set<IModFile> used) implements IDiscoveryPipeline {
        @Override
        public Optional<IModFile> addPath(List<Path> groupedPaths, ModFileDiscoveryAttributes attributes, IncompatibleFileReporting reporting) {
            return delegate.addPath(groupedPaths, attributes, reporting);
        }

        @Override
        public Optional<IModFile> addJarContent(JarContents contents, ModFileDiscoveryAttributes attributes, IncompatibleFileReporting reporting) {
            return delegate.addJarContent(contents, attributes, reporting);
        }

        @Override
        public boolean addModFile(IModFile modFile) {
            for (IModFile f = modFile; f != null; f = f.getDiscoveryAttributes().parent()) {
                used.add(f);
            }
            return delegate.addModFile(modFile);
        }

        @Override
        public IModFile readModFile(JarContents jarContents, ModFileDiscoveryAttributes attributes) {
            return delegate.readModFile(jarContents, attributes);
        }

        @Override
        public void addIssue(ModLoadingIssue issue) {
            delegate.addIssue(issue);
        }
    }
}
