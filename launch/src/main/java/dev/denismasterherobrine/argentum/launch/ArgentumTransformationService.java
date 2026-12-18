package dev.denismasterherobrine.argentum.launch;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.PluginSwap;
import dev.denismasterherobrine.argentum.launch.io.JarPrefetcher;
import dev.denismasterherobrine.argentum.launch.io.ZipFsTuner;
import dev.denismasterherobrine.argentum.launch.layer.GameLayerBuilder;
import dev.denismasterherobrine.argentum.launch.patch.AccessTransformerIndex;
import dev.denismasterherobrine.argentum.launch.scan.PreparedToml;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ArgentumTransformationService implements ITransformationService {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");

    @Override
    public @NotNull String name() {
        return "argentum";
    }

    @Override
    public void onLoad(IEnvironment env, Set<String> otherServices) {
        StartupTimeline.mark("argentum.service.onLoad");
        LOG.info("Argentum {} launch component loading (other services: {})", version(), otherServices);
        EarlyStart.finish();
        if (!LaunchConfig.get().disabled) {
            JarPrefetcher.prefetchDirectory(net.neoforged.fml.loading.FMLPaths.MODSDIR.get());
            dev.denismasterherobrine.argentum.launch.patch.EarlyWindowRepair.watch();
        }
    }

    @Override
    public void initialize(IEnvironment environment) {
        LaunchConfig config = LaunchConfig.load();
        if (config.timeline) {
            StartupTimeline.installShutdownHook();
        }
        if (config.disabled) {
            LOG.info("Argentum disabled via -Dargentum.disable=true (timeline still recorded)");
            return;
        }
        plainClientConsole(config, environment);
        PluginSwap.install(config);
        PluginSwap.registerLaunchHook(config);
        AccessTransformerIndex.install();
        StartupTimeline.mark("argentum.service.initialized");
    }

    @Override
    public List<Resource> completeScan(IModuleLayerManager layerManager) {
        StartupTimeline.mark("modlauncher.completeScan");
        PreparedToml.clear();
        ZipFsTuner.tuneAll();
        JarPrefetcher.prefetch(JarPrefetcher.regularFiles(ZipFsTuner.allJarPaths()));
        GameLayerBuilder.install();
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
