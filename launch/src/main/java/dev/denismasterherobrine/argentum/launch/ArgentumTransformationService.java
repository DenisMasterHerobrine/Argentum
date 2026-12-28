package dev.denismasterherobrine.argentum.launch;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.PluginSwap;
import dev.denismasterherobrine.argentum.launch.io.JarPrefetcher;
import dev.denismasterherobrine.argentum.launch.io.ZipFsTuner;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.loader.OnModLauncher;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Loaded by NeoForge and by Forge: must not name a class only one of them has.
public final class ArgentumTransformationService implements ITransformationService {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    // Null if this loader's part could not be started: then nothing is optimized.
    private static final OnModLauncher LOADER = LoaderBackend.get() instanceof OnModLauncher loader ? loader : null;

    @Override
    public @NotNull String name() {
        return "argentum";
    }

    @Override
    public void onLoad(IEnvironment env, Set<String> otherServices) {
        StartupTimeline.mark("argentum.service.onLoad");
        LOG.info("Argentum {} launch component loading (other services: {})", version(), otherServices);
        if (LOADER == null) {
            return;
        }
        LOADER.serviceLoading();
        EarlyStart.finish();
        if (!LaunchConfig.get().disabled) {
            JarPrefetcher.prefetchDirectory(LoaderBackend.get().modsDir());
            LOADER.serviceLoaded();
        }
    }

    @Override
    public void initialize(IEnvironment environment) {
        if (LOADER == null) {
            return;
        }
        LaunchConfig config = LaunchConfig.load();
        if (config.timeline) {
            StartupTimeline.installShutdownHook();
        }
        if (config.disabled) {
            if (!LaunchConfig.refused()) {
                LOG.info("Argentum disabled via -Dargentum.disable=true (timeline still recorded)");
            }
            return;
        }
        plainClientConsole(config, environment);
        PluginSwap.install(config);
        PluginSwap.registerLaunchHook(config);
        LOADER.initialized(config, environment);
        StartupTimeline.mark("argentum.service.initialized");
    }

    @Override
    public List<Resource> completeScan(IModuleLayerManager layerManager) {
        StartupTimeline.mark("modlauncher.completeScan");
        if (LOADER != null) {
            ZipFsTuner.tuneAll();
            JarPrefetcher.prefetch(JarPrefetcher.regularFiles(ZipFsTuner.allJarPaths()));
            LOADER.scanned();
        }
        return List.of();
    }

    @Override
    public @NotNull List<? extends ITransformer<?>> transformers() {
        return List.of();
    }

    private static void plainClientConsole(LaunchConfig config, IEnvironment environment) {
        if (!config.feature("plain_client_console") || System.getProperty("terminal.jline") != null) {
            return;
        }
        String target = environment.getProperty(IEnvironment.Keys.LAUNCHTARGET.get()).orElse("");
        if (target.contains("client")) {
            System.setProperty("terminal.jline", "false");
            LOG.debug("Client console without a JLine terminal (launch target {})", target);
        }
    }

    private static String version() {
        String v = ArgentumTransformationService.class.getPackage().getImplementationVersion();
        return v != null ? v : "dev";
    }
}
