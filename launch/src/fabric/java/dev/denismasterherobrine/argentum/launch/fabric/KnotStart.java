package dev.denismasterherobrine.argentum.launch.fabric;

import dev.denismasterherobrine.argentum.launch.EarlyStart;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class KnotStart {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");

    private KnotStart() {}

    static void run() {
        try {
            if (!(LoaderBackend.get() instanceof KnotBackend)) {
                return; // Quilt, or a loader that runs Fabric mods: the game part works alone
            }
            EarlyStart.begin(null);
            LaunchConfig config = LaunchConfig.get();
            LOG.info("Argentum {} launch component on Fabric Loader {}", version("argentum"), version("fabricloader"));
            if (config.timeline) {
                StartupTimeline.installShutdownHook();
            }
            // Must precede the start of Mixin.
            EarlyStart.finish();
            if (!config.disabled) {
                KnotClassLoading.install(config);
            }
        } catch (Throwable t) {
            LOG.warn("Argentum's launch component could not start; the game loads as usual", t);
        }
    }

    private static String version(String mod) {
        return FabricLoader.getInstance().getModContainer(mod).map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
    }
}
