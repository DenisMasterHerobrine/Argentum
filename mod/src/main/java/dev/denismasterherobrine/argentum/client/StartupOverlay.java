package dev.denismasterherobrine.argentum.client;

import dev.denismasterherobrine.argentum.LaunchBridge;

public final class StartupOverlay {
    private static final long FADE_MS = 2000L;
    private static boolean finished;

    private StartupOverlay() {}

    // When the fade began, for the loading screen that has just ended. Never below zero: the client's clock starts with its window, and to the game a
    // negative time means that loading has not ended. It would stay on the loading screen forever.
    public static long fadeOutStart(long now) {
        return skipFade() ? Math.max(0L, now - FADE_MS) : now;
    }

    private static synchronized boolean skipFade() {
        if (finished) {
            return false;
        }
        finished = true;
        boolean skip = LaunchBridge.feature("skip_loading_fade", true);
        LaunchBridge.mark(skip ? "overlay.finished (fade skipped)" : "overlay.finished");
        return skip;
    }
}
