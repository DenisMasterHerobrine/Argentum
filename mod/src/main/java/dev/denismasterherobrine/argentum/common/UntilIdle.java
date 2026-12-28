package dev.denismasterherobrine.argentum.common;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

// For what is made for a burst of work: dropped half a minute after its last use.
public final class UntilIdle {
    private static final long NANOS = TimeUnit.SECONDS.toNanos(30);
    private volatile long lastUse = System.nanoTime();

    public void used() {
        this.lastUse = System.nanoTime();
    }

    public void then(Runnable drop) {
        long left = NANOS - (System.nanoTime() - this.lastUse);
        if (left <= 0) {
            drop.run();
        } else {
            CompletableFuture.delayedExecutor(left, TimeUnit.NANOSECONDS).execute(() -> this.then(drop));
        }
    }
}
