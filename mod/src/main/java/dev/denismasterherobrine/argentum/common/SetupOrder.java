package dev.denismasterherobrine.argentum.common;

import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class SetupOrder {
    private static final long PATIENCE_MS = 4000;
    private static final CountDownLatch COMMON = new CountDownLatch(1);
    private static final CountDownLatch SIDED = new CountDownLatch(1);
    private static volatile boolean loading;

    private SetupOrder() {}

    public static void expected() {
        loading = true;
    }

    public static void commonSetupDone() {
        if (COMMON.getCount() > 0) {
            LaunchBridge.mark("mods.common_setup.done");
        }
        COMMON.countDown();
    }

    public static void sidedSetupDone() {
        if (SIDED.getCount() > 0) {
            LaunchBridge.mark("mods.sided_setup.done");
        }
        SIDED.countDown();
    }

    public static void over() {
        COMMON.countDown();
        SIDED.countDown();
    }

    public static void startupOver() {
        loading = false;
    }

    public static void awaitCommonSetup() {
        await(COMMON, "models.additional.start");
    }

    public static void awaitSidedSetup() {
        await(SIDED, "models.load.start");
    }

    private static void await(CountDownLatch latch, String what) {
        if (!loading) {
            return;
        }
        long start = System.nanoTime();
        boolean open = latch.getCount() == 0;
        if (!open) {
            try {
                open = latch.await(PATIENCE_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        LaunchBridge.mark(what + " (waited " + (System.nanoTime() - start) / 1_000_000L + " ms for mods' setup" + (open ? ")" : ", which goes on)"));
    }
}
