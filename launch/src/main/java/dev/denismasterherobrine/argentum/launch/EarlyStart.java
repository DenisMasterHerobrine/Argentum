package dev.denismasterherobrine.argentum.launch;

import dev.denismasterherobrine.argentum.launch.diag.StartupProfile;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.io.JarPrefetcher;
import dev.denismasterherobrine.argentum.launch.jvm.JvmPolicy;
import dev.denismasterherobrine.argentum.launch.jvm.ThreadBoost;
import dev.denismasterherobrine.argentum.launch.loader.GameVersions;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.patch.MixinBytecodePatch;
import dev.denismasterherobrine.argentum.launch.patch.MixinMetadataPatch;
import dev.denismasterherobrine.argentum.launch.patch.MixinTransformerPatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyStart {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static volatile Thread thread;
    private static volatile Thread main;

    private EarlyStart() {}

    // version: null if the loader has not said it.
    public static void begin(String version) {
        StartupProfile.startIfRequested();
        // Before anything is patched.
        gameVersionKnown(version != null ? version : LoaderBackend.get().earlyMinecraftVersion());
        start();
    }

    // For the launches in which the loader does not call Argentum that early.
    public static void startIfMissed() {
        if (thread == null) {
            StartupProfile.startIfRequested();
            start();
        }
    }

    private static void start() {
        StartupTimeline.mark("argentum.early_start");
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
            LoaderBackend backend = LoaderBackend.get();
            backend.beforeLibraryPatches();
            patchLibraries();
            backend.earlyStart();
            JarPrefetcher.prefetchDirectory(LoaderBackend.get().modsDir());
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
            MixinTransformerPatch.apply();
            LoaderBackend.get().patchOwnLibraries();
        }
    }

    public static void finish() {
        patchLibraries();
    }

    public static void gameVersionKnown(String version) {
        if (!GameVersions.isSupported(version)) {
            LaunchConfig.refuse(version);
        }
    }
}
