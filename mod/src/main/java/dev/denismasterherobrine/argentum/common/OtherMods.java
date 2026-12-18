package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import org.slf4j.Logger;

public final class OtherMods {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String MODERNFIX_PLUGIN = "org.embeddedt.modernfix.core.ModernFixMixinPlugin";
    private static final String MODERNFIX_MIXINS = "org.embeddedt.modernfix.common.mixin.";

    private OtherMods() {}

    public static String version(String modId) {
        try {
            LoadingModList list = LoadingModList.get();
            ModFileInfo file = list == null ? null : list.getModFileById(modId);
            return file == null || file.getMods().isEmpty() ? null : file.getMods().getFirst().getVersion().toString();
        } catch (Throwable t) {
            LOGGER.warn("Could not determine the version of {}", modId, t);
            return null;
        }
    }

    public static boolean loaded(String modId) {
        return version(modId) != null;
    }

    public static boolean modernFixLazyBlockStateCaches() {
        return modernFixApplies("perf.reduce_blockstate_cache_rebuilds.BlockStateBaseMixin", true);
    }

    public static boolean modernFixDynamicResources() {
        return modernFixApplies("perf.dynamic_resources.ModelBakeryMixin", false);
    }

    private static boolean modernFixApplies(String mixin, boolean fallback) {
        Boolean known = MODERNFIX_ANSWERS.get(mixin);
        if (known != null) {
            return known;
        }
        if (!loaded("modernfix")) {
            return false;
        }
        try {
            Class<?> plugin = Class.forName(MODERNFIX_PLUGIN, false, OtherMods.class.getClassLoader());
            Object instance = plugin.getField("instance").get(null);
            if (instance != null) {
                Method shouldApply = plugin.getMethod("shouldApplyMixin", String.class, String.class);
                boolean applies = (Boolean) shouldApply.invoke(instance, "", MODERNFIX_MIXINS + mixin);
                MODERNFIX_ANSWERS.put(mixin, applies);
                return applies;
            }
        } catch (Throwable t) {
            LOGGER.warn("Could not ask ModernFix whether {} is active; assuming {}", mixin, fallback, t);
        }
        return fallback;
    }

    private static final java.util.Map<String, Boolean> MODERNFIX_ANSWERS = new java.util.concurrent.ConcurrentHashMap<>();
}
