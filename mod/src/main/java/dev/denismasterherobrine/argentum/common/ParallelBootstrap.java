package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
//? if !fabric {
import net.neoforged.fml.CrashReportCallables;
import net.neoforged.fml.ISystemReportExtender;
//?}
import org.slf4j.Logger;

public final class ParallelBootstrap {
    private static final Logger LOGGER = LogUtils.getLogger();

    //? if !fabric {
    // Set on the preloading thread only.
    private static final ThreadLocal<List<ISystemReportExtender>> PRELOAD_CALLBACKS = new ThreadLocal<>();
    //?}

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

    // For games that build them inside the bootstrap. A mod's code in them may use what the bootstrap is making, which works on its thread only: on
    // another one the two would wait for each other forever.
    public static void dataFixersAhead(Runnable build) {
        if (!enabled()) {
            return;
        }
        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                String changed = DataFixerMixins.first();
                if (changed != null) {
                    LOGGER.info("The data fixers are built by the bootstrap as usual: {}", changed);
                    LaunchBridge.mark("bootstrap.datafixers (left to the bootstrap: " + changed + ")");
                    return;
                }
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
        //? if !fabric {
        // Mods add theirs while the preload runs; they are not called for it, as in the original order.
        List<ISystemReportExtender> callbacks = CrashReportCallables.allCrashCallables();
        //?}
        Thread thread = new Thread(() -> {
            //? if !fabric
            PRELOAD_CALLBACKS.set(callbacks);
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

    //? if !fabric {
    public static List<ISystemReportExtender> preloadCallbacks() {
        return PRELOAD_CALLBACKS.get();
    }
    //?}
}
