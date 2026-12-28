package dev.denismasterherobrine.argentum.launch.diag;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.Recording;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StartupProfile {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/profile");
    private static final String REQUEST = "profile";
    private static final String OUTPUT = "argentum-startup.jfr";

    private StartupProfile() {}

    public static void startIfRequested() {
        try {
            Path gameDir = LoaderBackend.get().gameDir();
            Path request = gameDir == null ? null : gameDir.resolve(".argentum").resolve(REQUEST);
            if (request == null || !Files.isRegularFile(request)) {
                return;
            }
            String text = Files.readString(request).trim();
            int later = text.isEmpty() ? 0 : Integer.parseInt(text);
            if (later > 0) {
                Files.writeString(request, Integer.toString(later - 1));
                return;
            }
            Files.delete(request);
            Thread t = new Thread(() -> record(gameDir.resolve("logs").resolve(OUTPUT)), "argentum-profile");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            LOG.warn("Cannot tell whether this startup is to be recorded: {}", e.toString());
        }
    }

    private static void record(Path output) {
        try {
            try {
                Class<?> options = Class.forName("jdk.jfr.internal.Options");
                Internals.lookup().findStatic(options, "setStackDepth", MethodType.methodType(void.class, Integer.class)).invoke(Integer.valueOf(256));
            } catch (Throwable t) {
                LOG.debug("Recording with the default stack depth ({})", t.toString());
            }
            Recording r = new Recording();
            r.setName("argentum-startup");
            r.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10));
            r.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(20));
            for (String waiting : new String[] {"jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "jdk.ThreadPark", "jdk.ThreadSleep", "jdk.FileRead"}) {
                r.enable(waiting).withThreshold(Duration.ofMillis(1)).withStackTrace();
            }
            r.enable("jdk.GCPhasePause").withoutThreshold();
            r.enable("jdk.ExecuteVMOperation").withThreshold(Duration.ofMillis(1));
            r.enable("jdk.ThreadCPULoad").withPeriod(Duration.ofMillis(500));
            r.enable("jdk.CPULoad").withPeriod(Duration.ofMillis(500));
            r.enable("jdk.Compilation").withThreshold(Duration.ofMillis(50));
            r.enable("jdk.JVMInformation");
            r.start();
            StartupTimeline.mark("profile.started");
            StartupTimeline.onFinish(() -> {
                try (r) {
                    r.stop();
                    r.dump(output);
                    LOG.info("Startup recording written to {}", output);
                } catch (Exception e) {
                    LOG.warn("Could not write {}", output, e);
                }
            });
        } catch (Throwable t) {
            LOG.warn("This startup cannot be recorded", t);
        }
    }
}
