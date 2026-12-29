package dev.denismasterherobrine.argentum;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

public final class LaunchBridge {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean PRESENT = probe();

    // For timing runs: quit as soon as the title screen or the server is up.
    public static final boolean EXIT_WHEN_LOADED = Boolean.getBoolean("argentum.exitWhenLoaded");

    private LaunchBridge() {}

    private static boolean probe() {
        try {
            return dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.isActive();
        } catch (LinkageError e) {
            LOGGER.warn("Argentum launch component not present; only in-game optimizations are active ({})", e.toString());
            return false;
        }
    }

    public static boolean present() {
        return PRESENT;
    }

    public static boolean feature(String key, boolean fallback) {
        if (PRESENT) {
            return dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.feature(key);
        }
        return fallback && !Boolean.getBoolean("argentum.disable");
    }

    public static boolean startupInProgress() {
        return PRESENT && dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.isStartupInProgress();
    }

    public static java.util.stream.Stream<java.nio.file.Path> indexedPackFind(java.nio.file.Path start) {
        return PRESENT ? dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.indexedPackFind(start) : null;
    }

    public static void boosted(Runnable work) {
        boolean boosted = PRESENT && dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.boost();
        try {
            work.run();
        } finally {
            if (boosted) {
                dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.calm();
            }
        }
    }

    public static void orderDependents() {
        if (PRESENT) {
            dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.orderDependents();
        }
    }

    public static void modsConstructed() {
        if (PRESENT) {
            dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.modsConstructed();
        }
    }

    public static String[] packIndex(java.nio.file.Path packRoot) {
        return PRESENT ? dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.packIndex(packRoot) : null;
    }

    public static boolean packFileAbsent(java.nio.file.Path packRoot, String relative) {
        return PRESENT && dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.packFileAbsent(packRoot, relative);
    }

    public static boolean packPathAbsent(java.nio.file.Path path) {
        return PRESENT && dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.packPathAbsent(path);
    }

    public static void verifyPackFind(java.nio.file.Path start, java.util.List<java.nio.file.Path> indexed, java.util.List<java.nio.file.Path> walked) {
        if (PRESENT) {
            dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.verifyPackFind(start, indexed, walked);
        }
    }

    // The classes each mixin config changes. A key that starts with "unknown" says why they are not known.
    public static java.util.Map<String, java.util.Set<String>> mixinTargets() {
        return PRESENT ? dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.mixinTargets() : java.util.Map.of("unknown: no launch component", java.util.Set.of());
    }

    // The class a class of the game or of a mod extends; null if it is not known.
    public static String classAbove(String internalName) {
        return PRESENT ? dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.classAbove(internalName) : null;
    }

    public static void mark(String name) {
        if (PRESENT) {
            dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.mark(name);
        }
    }

    public static void finish(String finalMark) {
        if (PRESENT) {
            dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.finish(finalMark);
        }
    }
}
