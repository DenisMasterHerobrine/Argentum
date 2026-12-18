package dev.denismasterherobrine.argentum.client;

import dev.denismasterherobrine.argentum.LaunchBridge;

public final class StartupOverlay {
    private static boolean finished;

    private StartupOverlay() {}

    public static synchronized boolean skipFade() {
        if (finished) {
            return false;
        }
        finished = true;
        boolean skip = LaunchBridge.feature("skip_loading_fade", true);
        LaunchBridge.mark(skip ? "overlay.finished (fade skipped)" : "overlay.finished");
        return skip;
    }
}
