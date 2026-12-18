package dev.denismasterherobrine.argentum.client.compat;

import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.concurrent.ForkJoinTask;

public final class SharedSoundsAside {
    private static volatile ForkJoinTask<?> task;

    private SharedSoundsAside() {}

    public static void start(Runnable work) {
        task = ParallelWork.pool().submit(() -> {
            long start = System.nanoTime();
            work.run();
            LaunchBridge.mark("compat.silicium.shared_sounds worked out aside (" + (System.nanoTime() - start) / 1_000_000L + " ms)");
        });
    }

    public static void await() {
        ForkJoinTask<?> t = task;
        if (t != null) {
            t.join();
            task = null;
        }
    }
}
