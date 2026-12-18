package dev.denismasterherobrine.argentum.launch.discovery;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.fml.loading.moddiscovery.locators.ModsFolderLocator;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ParallelModsFolderLocator implements IModFileCandidateLocator {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");

    private final ModsFolderLocator original;
    private final Path folder;

    private ParallelModsFolderLocator(ModsFolderLocator original, Path folder) {
        this.original = original;
        this.folder = folder;
    }

    static void install(IDiscoveryPipeline pipeline) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("parallel_mod_discovery") || !LockFreeJarContents.available()) {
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
            List<?> locators = (List<?>) lookup.findGetter(discovererClass, "modFileLocators", List.class).invoke(discoverer);
            Object[] slots = slotsOf(lookup, locators);
            Path modsDir = FMLPaths.MODSDIR.get();
            int self = -1;
            int target = -1;
            for (int i = 0; i < slots.length; i++) {
                Object l = slots[i];
                if (l instanceof ArgentumModLocator) {
                    self = i;
                } else if (l != null && l.getClass() == ModsFolderLocator.class && target < 0
                        && modsDir.equals(lookup.findGetter(ModsFolderLocator.class, "modFolder", Path.class).invoke(l))) {
                    target = i;
                }
            }
            if (target < 0 || self < 0 || target < self) {
                LOG.info("Mods folder locator not found after Argentum's ({} / {}); mods folder jars are opened by FML", self, target);
                return;
            }
            slots[target] = new ParallelModsFolderLocator((ModsFolderLocator) slots[target], modsDir);
            if (NestedJarOpener.available()) {
                Object[] dependencySlots = slotsOf(lookup, (List<?>) lookup.findGetter(discovererClass, "dependencyLocators", List.class).invoke(discoverer));
                for (int i = 0; i < dependencySlots.length; i++) {
                    if (dependencySlots[i] != null && dependencySlots[i].getClass() == JarInJarDependencyLocator.class) {
                        dependencySlots[i] = new ParallelJarInJarLocator((JarInJarDependencyLocator) dependencySlots[i]);
                    }
                }
            }
        } catch (Throwable t) {
            LOG.info("Could not take the mods folder locator's place; mods folder jars are opened by FML: {}", t.toString());
        }
    }

    private static Object[] slotsOf(MethodHandles.Lookup lookup, List<?> list) throws Throwable {
        Class<?> c = list.getClass();
        if (c.getName().equals("java.util.ImmutableCollections$ListN")) {
            return (Object[]) lookup.findGetter(c, "elements", Object[].class).invoke(list);
        }
        if (c == ArrayList.class) {
            return (Object[]) lookup.findGetter(ArrayList.class, "elementData", Object[].class).invoke(list);
        }
        throw new IllegalStateException("locator list is a " + c.getName());
    }

    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        List<Path> files;
        try {
            files = EarlyJars.jarsIn(folder);
        } catch (UncheckedIOException | IOException e) {
            original.findCandidates(context, pipeline);
            return;
        }
        long start = System.nanoTime();
        List<CompletableFuture<LockFreeJarContents.Opened>> opened = new ArrayList<>(files.size());
        try {
            for (Path file : files) {
                opened.add(!Files.isRegularFile(file) || context.isLocated(file) ? null : EarlyJars.open(file));
            }
            int ahead = 0;
            for (int i = 0; i < files.size(); i++) {
                Path file = files.get(i);
                CompletableFuture<LockFreeJarContents.Opened> future = opened.get(i);
                if (!Files.isRegularFile(file)) {
                    pipeline.addIssue(ModLoadingIssue.warning("fml.modloadingissue.brokenfile.unknown").withAffectedPath(file));
                    continue;
                }
                LockFreeJarContents.Opened jar = future == null ? null : future.join();
                if (jar == null) {
                    pipeline.addPath(file, ModFileDiscoveryAttributes.DEFAULT, IncompatibleFileReporting.WARN_ALWAYS);
                    continue;
                }
                if (!context.addLocated(file)) {
                    continue;
                }
                EarlyJars.taken(file);
                LockFreeJarContents.register(jar);
                pipeline.addJarContent(jar.contents(), ModFileDiscoveryAttributes.DEFAULT, IncompatibleFileReporting.WARN_ALWAYS);
                ahead++;
            }
            StartupTimeline.mark(String.format(Locale.ROOT, "discovery.mods_folder (%d jars, %d opened on %d threads, %d ms)",
                    files.size(), ahead, EarlyJars.threads(), (System.nanoTime() - start) / 1_000_000));
        } finally {
            EarlyJars.closeRest();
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
