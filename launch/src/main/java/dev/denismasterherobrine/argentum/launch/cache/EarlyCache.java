package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class EarlyCache {
    private static final long PATIENCE_SECONDS = 30;
    private static volatile CompletableFuture<ClassCacheStore.Prepared> store;

    private EarlyCache() {}

    public static void start(Executor executor) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("class_cache")) {
            return;
        }
        Path dir = LoaderBackend.get().gameDir().resolve(".argentum").resolve("classes");
        store = CompletableFuture.supplyAsync(() -> {
            ClassCacheStore.Prepared prepared = ClassCacheStore.prepare(dir);
            if (prepared != null) {
                readAhead(prepared.files());
            }
            return prepared;
        }, executor);
    }

    // Asked for while the first class of the game loads: a disk that does not answer must not hold it up forever. Null: opened where it is needed.
    public static ClassCacheStore.Prepared takeStore() {
        CompletableFuture<ClassCacheStore.Prepared> f = store;
        store = null;
        try {
            return f == null ? null : f.get(PATIENCE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException e) {
            return null;
        }
    }

    private static void readAhead(List<Path> files) {
        Thread thread = new Thread(() -> {
            ByteBuffer buffer = ByteBuffer.allocateDirect(1 << 20);
            for (Path file : files) {
                try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
                    do {
                        buffer.clear();
                    } while (ch.read(buffer) > 0);
                } catch (IOException e) {
                    return;
                }
            }
        }, "argentum-class-cache-read");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }
}
