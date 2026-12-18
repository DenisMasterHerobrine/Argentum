package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.concurrent.atomic.AtomicInteger;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;

public final class BallistixCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicInteger SKIPPED = new AtomicInteger();

    private BallistixCompat() {}

    public static boolean skipCacheWarmUp() {
        try {
            Object config = Class.forName("ballistix.common.settings.BallistixConfig", false, BallistixCompat.class.getClassLoader())
                    .getField("INSTANCE").get(null);
            Object option = config.getClass().getField("SHOULD_CACHE_EXPLOSIONS").get(config);
            if (option instanceof ModConfigSpec.BooleanValue value && !value.get()) {
                LaunchBridge.mark("compat.ballistix.cache_warmup skipped #" + SKIPPED.incrementAndGet() + " (should_cache_explosions = false)");
                return true;
            }
        } catch (Throwable t) {
            LOGGER.debug("Could not read Ballistix's should_cache_explosions; its cache warm-up runs unchanged", t);
        }
        return false;
    }
}
