package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.reflect.Field;
import java.util.List;
import org.slf4j.Logger;

public final class DragonLibCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String MODEL_EVENTS = "de.mrjulsen.mcdragonlib.events.client.ModelEvents";

    private DragonLibCompat() {}

    public static boolean modelPassIdle() {
        try {
            Object event = Class.forName(MODEL_EVENTS, false, DragonLibCompat.class.getClassLoader()).getField("MODIFY_MODELS").get(null);
            if (event == null) {
                return false;
            }
            Field listeners = event.getClass().getDeclaredField("listeners");
            listeners.setAccessible(true);
            if (listeners.get(event) instanceof List<?> list && list.isEmpty()) {
                LaunchBridge.mark("compat.dragonlib.model_pass skipped (nothing listens to MODIFY_MODELS)");
                return true;
            }
            LOGGER.debug("DragonLib's MODIFY_MODELS has listeners; its model pass runs unchanged");
        } catch (Throwable t) {
            LOGGER.debug("Could not inspect DragonLib's MODIFY_MODELS listeners; its model pass runs unchanged", t);
        }
        return false;
    }
}
