package dev.denismasterherobrine.argentum.launch;

import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class Threads {
    private static volatile Executor pool;

    private Threads() {}

    public static int count(String step, int most) {
        int processors = Runtime.getRuntime().availableProcessors();
        int n = processors < 8 ? processors : processors * 5 / 8;
        return Math.max(1, Integer.getInteger("argentum.threads." + step, Math.min(n, most)));
    }

    // For reading jars and what is in them.
    public static Executor pool() {
        Executor p = pool;
        if (p == null) {
            synchronized (Threads.class) {
                p = pool;
                if (p == null) {
                    int threads = Math.max(2, count("jars", 16));
                    AtomicInteger counter = new AtomicInteger();
                    ThreadPoolExecutor executor = new ThreadPoolExecutor(threads, threads, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
                        Thread t = new Thread(r, "argentum-jar-open-" + counter.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    });
                    executor.allowCoreThreadTimeOut(true);
                    p = executor;
                    pool = p;
                }
            }
        }
        return p;
    }
}
