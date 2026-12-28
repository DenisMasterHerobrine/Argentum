package dev.denismasterherobrine.argentum.launch.jvm;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ThreadBoost {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static final long LOOK_EVERY_MS = 150;
    private static final Set<Thread> BOOSTED = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Thread> LIFTED = Collections.newSetFromMap(new WeakHashMap<>());
    private static boolean over;
    private static boolean unavailable;
    private static MethodHandle setPriority0;
    private static VarHandle holder;
    private static VarHandle priority;

    private ThreadBoost() {}

    // Thread.isVirtual() is not there on Java 17.
    private static boolean isVirtual(Thread t) {
        return t.getClass().getName().equals("java.lang.VirtualThread");
    }

    public static synchronized boolean boost(Thread t) {
        if (!enabled() || isVirtual(t) || BOOSTED.contains(t) || !tell(t, Thread.MAX_PRIORITY)) {
            return false;
        }
        LIFTED.remove(t);
        BOOSTED.add(t);
        return true;
    }

    public static void liftOthers() {
        synchronized (ThreadBoost.class) {
            if (!enabled()) {
                return;
            }
        }
        Thread t = new Thread(() -> {
            try {
                while (lift()) {
                    Thread.sleep(LOOK_EVERY_MS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "argentum-thread-priorities");
        t.setDaemon(true);
        t.start();
    }

    private static synchronized boolean lift() {
        if (!enabled()) {
            return false;
        }
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        Thread[] all = new Thread[root.activeCount() + 64];
        int n = root.enumerate(all, true);
        for (int i = 0; i < n; i++) {
            Thread t = all[i];
            if (t.getPriority() < Thread.NORM_PRIORITY && !BOOSTED.contains(t) && !LIFTED.contains(t)) {
                if (!tell(t, Thread.NORM_PRIORITY)) {
                    return false;
                }
                LIFTED.add(t);
            }
        }
        return true;
    }

    private static boolean enabled() {
        LaunchConfig config = LaunchConfig.get();
        return !over && !unavailable && !config.disabled && config.feature("boost_startup_threads");
    }

    // Only the OS is told: new threads inherit the Java priority.
    private static boolean tell(Thread t, int value) {
        try {
            if (setPriority0 == null) {
                try {
                    Class<?> fields = Class.forName("java.lang.Thread$FieldHolder");
                    holder = Internals.lookup().findVarHandle(Thread.class, "holder", fields);
                    priority = Internals.lookup().findVarHandle(fields, "priority", int.class);
                } catch (ClassNotFoundException e) {
                    // Before Java 19 the thread has it itself.
                    priority = Internals.lookup().findVarHandle(Thread.class, "priority", int.class);
                }
                setPriority0 = Internals.lookup().findVirtual(Thread.class, "setPriority0", MethodType.methodType(void.class, int.class));
            }
            int known = t.getPriority();
            setPriority0.invoke(t, value);
            priority.setVolatile(holder == null ? t : holder.get(t), known);
            return true;
        } catch (Throwable e) {
            unavailable = true;
            LOG.info("Startup threads keep their usual priority ({})", e.toString());
            return false;
        }
    }

    public static synchronized void calmCurrent() {
        Thread t = Thread.currentThread();
        if (BOOSTED.remove(t)) {
            t.setPriority(t.getPriority());
        }
    }

    public static synchronized void calmAll() {
        over = true;
        for (Set<Thread> threads : java.util.List.of(BOOSTED, LIFTED)) {
            for (Thread t : threads) {
                t.setPriority(t.getPriority());
            }
            threads.clear();
        }
    }
}
