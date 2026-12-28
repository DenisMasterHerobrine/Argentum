package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// The early window of NeoForge and of Forge, which it comes from: both have the defect.
public final class EarlyWindowRepair {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/window");
    private static final int ATTEMPTS = 3;

    private final Class<?> handler;
    private final Class<?> providers;
    private final Supplier<String[]> versions;

    private EarlyWindowRepair(Class<?> handler, Class<?> providers, Supplier<String[]> versions) {
        this.handler = handler;
        this.providers = providers;
        this.versions = versions;
    }

    // handler: the loader's ImmediateWindowHandler; providers: its ImmediateWindowProvider; versions: of the game and the loader, null while not known.
    public static void watch(Class<?> handler, Class<?> providers, Supplier<String[]> versions) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("early_window_repair")) {
            return;
        }
        Thread thread = new Thread(new EarlyWindowRepair(handler, providers, versions)::run, "argentum-early-window");
        thread.setDaemon(true);
        thread.start();
    }

    private void run() {
        try {
            Object window = displayWindow();
            if (window == null) {
                return;
            }
            Class<?> type = window.getClass();
            Field future = type.getDeclaredField("initializationFuture");
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                ScheduledFuture<?> setUp = (ScheduledFuture<?>) Internals.getField(window, type, "initializationFuture", ScheduledFuture.class);
                if (setUp == null) {
                    return;
                }
                try {
                    setUp.get(30, TimeUnit.SECONDS);
                    return;
                } catch (ExecutionException e) {
                    if (!readWhileConfigWasReloaded(e.getCause())) {
                        return;
                    }
                }
                String[] version = awaitVersion();
                if (version == null) {
                    return;
                }
                MethodHandle initRender = Internals.lookup().findVirtual(type, "initRender", MethodType.methodType(void.class, String.class, String.class));
                ScheduledExecutorService scheduler = (ScheduledExecutorService) Internals.getField(window, type, "renderScheduler", ScheduledExecutorService.class);
                ScheduledFuture<?> again = scheduler.schedule(() -> {
                    try {
                        initRender.invoke(window, version[0], version[1]);
                    } catch (RuntimeException | Error e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new IllegalStateException(t);
                    }
                }, 1, TimeUnit.MILLISECONDS);
                Internals.setField(window, future, again);
                LOG.warn("FML's early window read FML's config while that was being loaded again, and ended; it is set up once more");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            LOG.debug("FML's early window is not watched", t);
        }
    }

    private boolean readWhileConfigWasReloaded(Throwable t) {
        if (!(t instanceof NullPointerException)) {
            return false;
        }
        for (StackTraceElement frame : t.getStackTrace()) {
            if (frame.getClassName().equals(handler.getPackageName() + ".FMLConfig")) {
                return true;
            }
        }
        return false;
    }

    private String[] awaitVersion() throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            String[] version = versions.get();
            if (version != null) {
                return version;
            }
            Thread.sleep(10);
        }
        return null;
    }

    private Object displayWindow() throws Throwable {
        String displayWindow = handler.getPackageName().replace(".loading", ".earlydisplay") + ".DisplayWindow";
        Object provider = Internals.lookup().findStaticGetter(handler, "provider", providers).invoke();
        for (int depth = 0; provider != null && depth < 4; depth++) {
            if (provider.getClass().getName().equals(displayWindow)) {
                return provider;
            }
            Object inner = null;
            for (Field f : provider.getClass().getDeclaredFields()) {
                if (providers.isAssignableFrom(f.getType()) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    inner = Internals.lookup().unreflectGetter(f).invoke(provider);
                }
            }
            provider = inner;
        }
        return null;
    }
}
