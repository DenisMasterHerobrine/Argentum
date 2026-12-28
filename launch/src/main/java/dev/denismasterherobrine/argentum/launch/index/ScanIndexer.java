package dev.denismasterherobrine.argentum.launch.index;

import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ScanIndexer {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/index");
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private static volatile boolean complete;

    private ScanIndexer() {}

    public static void startOnce() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(ScanIndexer::run, "argentum-scan-indexer");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run() {
        try {
            String indexed = LoaderBackend.get().indexClasses();
            if (indexed == null) {
                LOG.warn("The mods' classes were not indexed; what needs the index stays passive");
                return;
            }
            complete = true;
            StartupTimeline.mark("index.complete (" + indexed + ")");
        } catch (Throwable t) {
            LOG.warn("Indexing the mods' classes failed; what needs the index stays passive", t);
        }
    }

    public static boolean complete() {
        return complete;
    }
}
