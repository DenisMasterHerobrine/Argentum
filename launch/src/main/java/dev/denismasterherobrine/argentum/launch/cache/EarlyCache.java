package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.neoforged.fml.loading.FMLPaths;

public final class EarlyCache {
    private static volatile CompletableFuture<ClassCacheStore.Prepared> store;

    private EarlyCache() {}

    public static void start(Executor executor) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("class_cache")) {
            return;
        }
        Path dir = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("classes");
        store = CompletableFuture.supplyAsync(() -> {
            ClassCacheStore.Prepared prepared = ClassCacheStore.prepare(dir);
            if (prepared != null) {
                readAhead(prepared.files());
            }
            return prepared;
        }, executor);
    }

    static ClassCacheStore.Prepared takeStore() {
        CompletableFuture<ClassCacheStore.Prepared> f = store;
        store = null;
        return f == null ? null : f.join();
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
