package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.locators.ModsFolderLocator;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ModsFolder {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");

    private ModsFolder() {}

    // Jars left out here are found by FML's own locator, which runs next and skips the ones already located.
    static void offer(ILaunchContext context, IDiscoveryPipeline pipeline) {
        LaunchConfig config = LaunchConfig.get();
        if (!config.feature("parallel_mod_discovery")) {
            return;
        }
        long start = System.nanoTime();
        try {
            List<Path> files = EarlyOpener.jarsIn(FMLPaths.MODSDIR.get());
            // As if FML's locator had found them: it is named in logs and crash reports.
            ModFileDiscoveryAttributes attributes = ModFileDiscoveryAttributes.DEFAULT.withLocator(new ModsFolderLocator());
            List<CompletableFuture<JarFileContents>> opened = new ArrayList<>(files.size());
            for (Path file : files) {
                opened.add(!Files.isRegularFile(file) || context.isLocated(file) ? null
                        : EarlyOpener.open(file).thenApplyAsync(jar -> prepare(jar, attributes, config), EarlyOpener.pool()));
            }
            int ahead = 0;
            for (int i = 0; i < files.size(); i++) {
                JarFileContents jar = opened.get(i) == null ? null : opened.get(i).join();
                if (jar == null || !context.addLocated(files.get(i))) {
                    continue;
                }
                EarlyOpener.taken(files.get(i));
                pipeline.addJarContent(jar, attributes, IncompatibleFileReporting.WARN_ALWAYS);
                ahead++;
            }
            StartupTimeline.mark(String.format(Locale.ROOT, "discovery.mods_folder (%d jars, %d opened on %d threads, %d ms)",
                    files.size(), ahead, EarlyOpener.THREADS, (System.nanoTime() - start) / 1_000_000));
        } catch (IOException | RuntimeException e) {
            LOG.info("The rest of the mods folder is left to FML: {}", e.toString());
        } finally {
            PreparedModFiles.clear();
            EarlyOpener.closeRest();
        }
    }

    private static JarFileContents prepare(JarFileContents jar, ModFileDiscoveryAttributes attributes, LaunchConfig config) {
        if (jar != null && config.feature("parallel_mod_metadata") && config.scanCache) {
            try {
                CachedFmlModFile mod = CachedFmlModFile.create(null, jar, attributes);
                if (mod != null) {
                    PreparedModFiles.put(jar, mod);
                }
            } catch (RuntimeException e) {
                // read again on FML's thread, which reports the problem
            }
        }
        return jar;
    }
}
