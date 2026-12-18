package dev.denismasterherobrine.argentum;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class ArgentumConfig {
    public static final ModConfigSpec CLIENT_SPEC;
    public static final ModConfigSpec.BooleanValue PARALLEL_MODEL_BAKING;
    public static final ModConfigSpec.BooleanValue PARALLEL_MODEL_LOADING;
    public static final ModConfigSpec.BooleanValue SHARED_MODEL_WORK_ONCE;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("models");
        PARALLEL_MODEL_BAKING = b.comment(
                "Bake block/item models on all cores instead of one background thread.",
                "Disable if a mod's custom model loader is not thread-safe.")
                .define("parallel_model_baking", true);
        PARALLEL_MODEL_LOADING = b.comment(
                "Parse block state definitions and load item models on all cores instead of one background thread.")
                .define("parallel_model_loading", true);
        SHARED_MODEL_WORK_ONCE = b.comment(
                "Load the dependencies and resolve the parents of a model shared by many block states once, not once per state.")
                .define("shared_model_work_once", true);
        b.pop();
        CLIENT_SPEC = b.build();
    }

    private ArgentumConfig() {}

    public static boolean parallelModelBaking() {
        return value("parallel_model_baking", PARALLEL_MODEL_BAKING);
    }

    public static boolean parallelModelLoading() {
        return value("parallel_model_loading", PARALLEL_MODEL_LOADING);
    }

    public static boolean sharedModelWorkOnce() {
        return value("shared_model_work_once", SHARED_MODEL_WORK_ONCE);
    }

    public static final boolean DISABLED = Boolean.getBoolean("argentum.disable");

    private static boolean value(String key, ModConfigSpec.BooleanValue value) {
        if (DISABLED) {
            return false;
        }
        String prop = System.getProperty("argentum." + key);
        if (prop != null) {
            return Boolean.parseBoolean(prop.trim());
        }
        try {
            return CLIENT_SPEC.isLoaded() ? value.get() : value.getDefault();
        } catch (IllegalStateException e) {
            return value.getDefault();
        }
    }
}
