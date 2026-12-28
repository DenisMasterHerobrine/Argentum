package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
//? if fabric {
/*import net.fabricmc.loader.api.FabricLoader;
*///?} else {
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
//?}
//? if neoforge && >1.21.4
/*import net.neoforged.fml.loading.FMLLoader;*/
import org.slf4j.Logger;

public final class OtherMods {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String MODERNFIX_PLUGIN = "org.embeddedt.modernfix.core.ModernFixMixinPlugin";
    private static final String MODERNFIX_MIXINS = "org.embeddedt.modernfix.common.mixin.";

    private OtherMods() {}

    //? if fabric {
    /*public static String version(String modId) {
        return FabricLoader.getInstance().getModContainer(modId).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }
    *///?} else {
    private static ModFileInfo file(String modId) {
        //? if >1.21.4 {
        /*LoadingModList list = FMLLoader.getCurrentOrNull() == null ? null : FMLLoader.getCurrent().getLoadingModList();
        *///?} else {
        LoadingModList list = LoadingModList.get();
        //?}
        return list == null ? null : list.getModFileById(modId);
    }

    public static String version(String modId) {
        try {
            ModFileInfo file = file(modId);
            return file == null || file.getMods().isEmpty() ? null : file.getMods().get(0).getVersion().toString();
        } catch (Throwable t) {
            LOGGER.warn("Could not determine the version of {}", modId, t);
            return null;
        }
    }
    //?}

    // -1 if the mod is not there or its version does not start with a number.
    public static int majorVersion(String modId) {
        String version = version(modId);
        int digits = 0;
        while (version != null && digits < version.length() && digits < 9 && Character.isDigit(version.charAt(digits))) {
            digits++;
        }
        return digits == 0 ? -1 : Integer.parseInt(version.substring(0, digits));
    }

    // The FerriteCore whose block state cache code was looked at; the one mixin for it fits all of these.
    public static final int FERRITECORE = /*? if >=26.1 {*/ /*9 *//*?} else if >1.21.4 {*/ /*8 *//*?} else if >=1.21 {*/ 7 /*?} else {*/ /*6 *//*?}*/;

    public static boolean loaded(String modId) {
        return version(modId) != null;
    }

    public static boolean modernFixLazyBlockStateCaches() {
        return modernFixApplies("perf.reduce_blockstate_cache_rebuilds.BlockStateBaseMixin", true);
    }

    // Assumed on when ModernFix does not answer: Argentum's own model loading beside it crashes the game.
    public static boolean modernFixDynamicResources() {
        return modernFixOption("perf.dynamic_resources", true);
    }

    // The ModernFix whose collecting of model locations (ModelBakeEventHelper) was looked at.
    public static boolean modernFixModelLocationsKnown() {
        String version = String.valueOf(version("modernfix"));
        return version.startsWith("5.27.") || version.startsWith("5.28.") || version.startsWith("5.29.");
    }

    // One of the names a class of ModernFix has had.
    public static boolean modernFixHas(String className) {
        try {
            return hasClass(Class.forName(MODERNFIX_PLUGIN, false, OtherMods.class.getClassLoader()), className);
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    // Do not time a reload when this is true: it would never finish.
    public static boolean modernFixStallsTimedReloads() {
        return /*? if >1.21.4 {*/ /*modernFixApplies("feature.measure_time.ProfiledReloadInstanceMixin", true) *//*?} else {*/ false /*?}*/;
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
            // Asked about a mixin it does not have, ModernFix logs an error.
            if (hasClass(plugin, MODERNFIX_PLUGIN) && !hasClass(plugin, MODERNFIX_MIXINS + mixin)) {
                MODERNFIX_ANSWERS.put(mixin, false);
                return false;
            }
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

    // By the name users know it by: ModernFix renames the mixins behind an option (5.29).
    private static boolean modernFixOption(String option, boolean fallback) {
        Boolean known = MODERNFIX_ANSWERS.get(option);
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
                Object config = plugin.getField("config").get(instance);
                java.util.Map<?, ?> options = (java.util.Map<?, ?>) config.getClass().getMethod("getOptionMap").invoke(config);
                // Asked about an option it does not have, ModernFix answers for the group it would be in.
                boolean on = options.containsKey("mixin." + option)
                        && (Boolean) plugin.getMethod("isOptionEnabled", String.class).invoke(instance, option + ".argentum");
                MODERNFIX_ANSWERS.put(option, on);
                return on;
            }
        } catch (Throwable t) {
            LOGGER.warn("Could not ask ModernFix whether {} is on; assuming {}", option, fallback, t);
            MODERNFIX_ANSWERS.put(option, fallback);
        }
        return fallback;
    }

    private static boolean hasClass(Class<?> neighbour, String name) {
        return neighbour.getClassLoader().getResource(name.replace('.', '/') + ".class") != null;
    }

    private static final java.util.Map<String, Boolean> MODERNFIX_ANSWERS = new java.util.concurrent.ConcurrentHashMap<>();
}
