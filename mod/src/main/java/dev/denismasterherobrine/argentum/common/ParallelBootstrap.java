package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.slf4j.Logger;

public final class ParallelBootstrap {
    private static final Logger LOGGER = LogUtils.getLogger();

    private ParallelBootstrap() {}

    public static boolean enabled() {
        return LaunchBridge.feature("parallel_bootstrap_work", true);
    }

    public static CompletableFuture<?> dataFixers(Supplier<CompletableFuture<?>> optimize) {
        if (!enabled()) {
            return optimize.get();
        }
        CompletableFuture<Object> result = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                optimize.get().whenComplete((value, failure) -> {
                    if (failure != null) {
                        result.completeExceptionally(failure);
                    } else {
                        result.complete(value);
                    }
                });
                LaunchBridge.mark(String.format(Locale.ROOT, "bootstrap.datafixers (built beside the bootstrap, %d ms)", (System.nanoTime() - start) / 1_000_000));
            } catch (Throwable t) {
                LOGGER.error("Building the data fixers failed", t);
                result.completeExceptionally(t);
            }
        }, "Argentum DataFixers");
        thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        thread.setDaemon(true);
        thread.start();
        return result;
    }

    public static void dataFixersAhead(Runnable build) {
        if (!enabled()) {
            return;
        }
        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                build.run();
                LaunchBridge.mark(String.format(Locale.ROOT, "bootstrap.datafixers (built beside the bootstrap, %d ms)", (System.nanoTime() - start) / 1_000_000));
            } catch (Throwable t) {
                LOGGER.debug("Building the data fixers ahead failed", t);
            }
        }, "Argentum DataFixers");
        thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        thread.setDaemon(true);
        thread.start();
    }

    public static void crashReportPreload(Runnable preload) {
        if (!enabled()) {
            preload.run();
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                preload.run();
            } catch (Throwable t) {
                LOGGER.warn("Preloading the crash report classes failed", t);
            }
        }, "Argentum CrashReport preload");
        thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        thread.setDaemon(true);
        thread.start();
    }
}
