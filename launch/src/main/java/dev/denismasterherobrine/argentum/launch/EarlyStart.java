package dev.denismasterherobrine.argentum.launch;

import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.diag.StartupProfile;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.discovery.EarlyJars;
import dev.denismasterherobrine.argentum.launch.io.JarPrefetcher;
import dev.denismasterherobrine.argentum.launch.jvm.JvmPolicy;
import dev.denismasterherobrine.argentum.launch.jvm.ThreadBoost;
import dev.denismasterherobrine.argentum.launch.patch.EventBusLockHelperPatch;
import dev.denismasterherobrine.argentum.launch.patch.MixinBytecodePatch;
import dev.denismasterherobrine.argentum.launch.patch.MixinMetadataPatch;
import dev.denismasterherobrine.argentum.launch.patch.ServiceModPatches;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.earlywindow.GraphicsBootstrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyStart implements GraphicsBootstrapper {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static volatile Thread thread;
    private static volatile Thread main;

    @Override
    public String name() {
        return "argentum";
    }

    @Override
    public void bootstrap(String[] arguments) {
        StartupTimeline.mark("argentum.early_start");
        StartupProfile.startIfRequested();
        main = Thread.currentThread();
        Thread t = new Thread(EarlyStart::run, "argentum-early-start");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    private static void run() {
        try {
            LaunchConfig config = LaunchConfig.get();
            if (config.disabled || !config.feature("early_start")) {
                return;
            }
            ThreadBoost.boost(main);
            ThreadBoost.liftOthers();
            JvmPolicy.lighten(config);
            // Must precede ModLauncher creating the services.
            ServiceModPatches.apply();
            patchLibraries();
            EarlyCache.start(task -> {
                Thread t = new Thread(task, "argentum-class-cache-open");
                t.setDaemon(true);
                t.start();
            });
            EarlyJars.start();
            JarPrefetcher.prefetchDirectory(FMLPaths.MODSDIR.get());
        } catch (Throwable t) {
            LOG.warn("Argentum's early start failed; the work is done where it is needed", t);
        }
    }

    private static boolean patched;

    private static synchronized void patchLibraries() {
        if (!patched) {
            patched = true;
            // Must precede the first use of these Mixin classes.
            MixinBytecodePatch.apply();
            MixinMetadataPatch.apply();
            EventBusLockHelperPatch.apply();
        }
    }

    static void finish() {
        patchLibraries();
    }
}
