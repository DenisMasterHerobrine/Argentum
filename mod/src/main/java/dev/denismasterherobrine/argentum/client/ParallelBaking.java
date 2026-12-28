package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.ArgentumConfig;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.slf4j.Logger;

public final class ParallelBaking {
    // Held where the game or a mod expects model loading on one thread. One lock for all of it: such code calls each other.
    public static final Object ONE_AT_A_TIME = new Object();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final long WARMUP_MAX_NANOS = 500_000_000L;
    private static final long WARMUP_FAST_ITEM_NANOS = 400_000L;
    private static final int WARMUP_FAST_STREAK = 16;

    private static <T> int warmUp(List<T> items, java.util.function.Consumer<T> action, AtomicInteger failures, String what) {
        long start = System.nanoTime();
        int done = 0;
        int streak = 0;
        while (done < items.size() && System.nanoTime() - start < WARMUP_MAX_NANOS) {
            T item = items.get(done);
            long t0 = System.nanoTime();
            try {
                action.accept(item);
            } catch (Throwable t) {
                failures.incrementAndGet();
                LOGGER.error("{} failed for {}", what, item, t);
            }
            done++;
            streak = System.nanoTime() - t0 < WARMUP_FAST_ITEM_NANOS ? streak + 1 : 0;
            if (streak >= WARMUP_FAST_STREAK) {
                break;
            }
        }
        return done;
    }

    private ParallelBaking() {}

    public static <T> void run(List<T> items, Consumer<T> action) {
        AtomicInteger failures = new AtomicInteger();
        LongAdder taskNanos = new LongAdder();
        LongAdder cpuNanos = new LongAdder();
        long wallStart = System.nanoTime();
        int warm = warmUp(items, action, failures, "Model task");
        List<T> rest = items.subList(warm, items.size());
        try {
            ParallelWork.pool().submit(() -> rest.parallelStream().forEach(item -> {
                long t0 = System.nanoTime();
                long c0 = THREADS.getCurrentThreadCpuTime();
                try {
                    action.accept(item);
                    taskNanos.add(System.nanoTime() - t0);
                    cpuNanos.add(THREADS.getCurrentThreadCpuTime() - c0);
                } catch (Throwable t) {
                    failures.incrementAndGet();
                    LOGGER.error("Parallel model task for {} failed", item, t);
                }
            })).join();
        } catch (Throwable t) {
            LOGGER.error("Parallel model loading failed; running sequentially", t);
            rest.forEach(action);
        }
        LaunchBridge.mark(String.format("  parallel batch: %d items (%d warm-up), wall %d ms, task time %d ms, cpu time %d ms, %d failures", items.size(), warm, (System.nanoTime() - wallStart) / 1_000_000L, taskNanos.sum() / 1_000_000L, cpuNanos.sum() / 1_000_000L, failures.get()));
    }

    public static <K, V> void forEach(Map<K, V> models, BiConsumer<K, V> action) {
        if (!ArgentumConfig.parallelModelBaking()) {
            LaunchBridge.mark("models.bake.start (sequential, " + models.size() + " models)");
            models.forEach(action);
            LaunchBridge.mark("models.bake.end");
            return;
        }
        List<Map.Entry<K, V>> entries = new ArrayList<>(models.entrySet());
        LaunchBridge.mark("models.bake.start (parallel, " + entries.size() + " models)");
        AtomicInteger failures = new AtomicInteger();
        LongAdder taskNanos = new LongAdder();
        LongAdder cpuNanos = new LongAdder();
        long wallStart = System.nanoTime();
        int warm = warmUp(entries, e -> action.accept(e.getKey(), e.getValue()), failures, "Bake");
        List<Map.Entry<K, V>> rest = entries.subList(warm, entries.size());
        try {
            ParallelWork.pool().submit(() -> rest.parallelStream().forEach(e -> {
                long t0 = System.nanoTime();
                long c0 = THREADS.getCurrentThreadCpuTime();
                try {
                    action.accept(e.getKey(), e.getValue());
                    taskNanos.add(System.nanoTime() - t0);
                    cpuNanos.add(THREADS.getCurrentThreadCpuTime() - c0);
                } catch (Throwable t) {
                    failures.incrementAndGet();
                    LOGGER.error("Parallel bake of {} failed", e.getKey(), t);
                }
            })).join();
        } catch (Throwable t) {
            LOGGER.error("Parallel model baking failed; baking the rest sequentially", t);
            rest.forEach(e -> action.accept(e.getKey(), e.getValue()));
        }
        LaunchBridge.mark(String.format("models.bake.end (%d warm-up, wall %d ms, task time %d ms, cpu time %d ms, %d failures)", warm, (System.nanoTime() - wallStart) / 1_000_000L, taskNanos.sum() / 1_000_000L, cpuNanos.sum() / 1_000_000L, failures.get()));
    }
}
