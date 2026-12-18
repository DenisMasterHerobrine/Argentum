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
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.ImmediateWindowHandler;
import net.neoforged.neoforgespi.earlywindow.ImmediateWindowProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyWindowRepair {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/window");
    private static final String DISPLAY_WINDOW = "net.neoforged.fml.earlydisplay.DisplayWindow";
    private static final int ATTEMPTS = 3;

    private EarlyWindowRepair() {}

    public static void watch() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("early_window_repair")) {
            return;
        }
        Thread thread = new Thread(EarlyWindowRepair::run, "argentum-early-window");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run() {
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
                var version = awaitVersion();
                if (version == null) {
                    return;
                }
                MethodHandle initRender = Internals.lookup().findVirtual(type, "initRender", MethodType.methodType(void.class, String.class, String.class));
                ScheduledExecutorService scheduler = (ScheduledExecutorService) Internals.getField(window, type, "renderScheduler", ScheduledExecutorService.class);
                ScheduledFuture<?> again = scheduler.schedule(() -> {
                    try {
                        initRender.invoke(window, version.mcVersion(), version.neoForgeVersion());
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

    private static boolean readWhileConfigWasReloaded(Throwable t) {
        if (!(t instanceof NullPointerException)) {
            return false;
        }
        for (StackTraceElement frame : t.getStackTrace()) {
            if (frame.getClassName().equals("net.neoforged.fml.loading.FMLConfig")) {
                return true;
            }
        }
        return false;
    }

    private static net.neoforged.fml.loading.VersionInfo awaitVersion() throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            net.neoforged.fml.loading.VersionInfo version = FMLLoader.versionInfo();
            if (version != null) {
                return version;
            }
            Thread.sleep(10);
        }
        return null;
    }

    private static Object displayWindow() throws Throwable {
        Object provider = Internals.lookup().findStaticGetter(ImmediateWindowHandler.class, "provider", ImmediateWindowProvider.class).invoke();
        for (int depth = 0; provider != null && depth < 4; depth++) {
            if (provider.getClass().getName().equals(DISPLAY_WINDOW)) {
                return provider;
            }
            Object inner = null;
            for (Field f : provider.getClass().getDeclaredFields()) {
                if (ImmediateWindowProvider.class.isAssignableFrom(f.getType()) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    inner = Internals.lookup().unreflectGetter(f).invoke(provider);
                }
            }
            provider = inner;
        }
        return null;
    }
}
