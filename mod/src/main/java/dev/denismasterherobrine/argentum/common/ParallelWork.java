package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.function.Consumer;
import org.slf4j.Logger;

public final class ParallelWork {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile ForkJoinPool pool;

    private ParallelWork() {}

    public static ForkJoinPool pool() {
        ForkJoinPool p = pool;
        if (p == null) {
            synchronized (ParallelWork.class) {
                p = pool;
                if (p == null) {
                    int parallelism = Math.max(2, Runtime.getRuntime().availableProcessors());
                    p = new ForkJoinPool(parallelism, pl -> {
                        ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pl);
                        t.setName("argentum-worker-" + t.getPoolIndex());
                        t.setDaemon(true);
                        // Game code running here expects the game's class loader.
                        t.setContextClassLoader(ParallelWork.class.getClassLoader());
                        return t;
                    }, null, true);
                    pool = p;
                }
            }
        }
        return p;
    }

    public static boolean isPool(ForkJoinPool p) {
        return p != null && p == pool;
    }

    public static <T> List<T> runCollectingFailures(List<T> items, Consumer<T> action, String what) {
        ConcurrentLinkedQueue<T> failed = new ConcurrentLinkedQueue<>();
        pool().submit(() -> items.parallelStream().forEach(item -> {
            try {
                action.accept(item);
            } catch (Throwable t) {
                failed.add(item);
                LOGGER.warn("{} failed on a worker thread for {}; it will be redone sequentially", what, item, t);
            }
        })).join();
        return new ArrayList<>(failed);
    }
}
