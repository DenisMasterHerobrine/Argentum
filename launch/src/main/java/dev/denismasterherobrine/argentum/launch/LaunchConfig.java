package dev.denismasterherobrine.argentum.launch;

import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LaunchConfig {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static final String FILE_NAME = "argentum-launch.toml";
    private static volatile LaunchConfig instance;

    private record Feature(String key, boolean def, boolean optimization, String comment) {}

    private static final List<Feature> ALL = List.of(
            new Feature("dist_cleaner_gate", true, true,
                    "Skip the per-class ASM parse of NeoForge's RuntimeDistCleaner for classes known to carry no @OnlyIn annotation."),
            new Feature("mixin_gate", true, true,
                    "Skip the Mixin transformer (and its global lock) for classes that no loaded mixin config targets."),
            new Feature("verify", false, false,
                    "Diagnostics: do not skip anything, but check every class that would have been skipped and log mismatches."),
            new Feature("startup_timeline", true, false,
                    "Record startup phases and class pipeline counters; written to logs/argentum-startup.txt."),
            new Feature("fast_scan", true, true,
                    "Scan mod jars in one pass directly from the zip central directory instead of walking the union file system."),
            new Feature("scan_cache", true, true,
                    "Keep a per-jar scan cache under <gameDir>/.argentum/scan (a changed jar only rebuilds its own entry)."),
            new Feature("fast_module_resolution", true, true,
                    "Resolve the module graph of the game layer directly instead of through the JDK resolver, whose cost grows with the cube of the number of mod jars."),
            new Feature("indexed_module_resources", true, true,
                    "Answer resource lookups outside of Java packages (mixin refmaps, service files) from an index of each mod jar instead of asking every jar."),
            new Feature("prefetch_mixin_classes", true, true,
                    "Read the mixin classes and their target classes on all cores while Mixin prepares its configs, instead of one after another on the main thread."),
            new Feature("mixin_internals_patch", true, true,
                    "Memoize Mixin's opcode name lookup, which otherwise reflects over all of ASM's opcode constants for every instruction it processes."),
            new Feature("event_bus_patch", true, true,
                    "NeoForge's event bus: look listener caches up in a concurrent map instead of a copy that is rebuilt after every newly registered listener (quadratic in the number of listeners)."),
            new Feature("zip_tuning", true, true,
                    "Read mod jars through memory-mapped, lock-free channels and skip the per-entry local header reads of the JDK zip file system."),
            new Feature("prefetch_jars", true, true,
                    "Read all jars once in the background at startup so that a cold start from a hard disk does not wait for thousands of seeks; stops by itself on cached or fast storage."),
            new Feature("parallel_blockstate_cache", true, true,
                    "Compute the block state caches (shapes, light, face sturdiness) of all blocks on all cores when the block registry is frozen."),
            new Feature("parallel_vanilla_block_caches", true, true,
                    "Compute the caches of Minecraft's own block states (done once while the game bootstraps) on all cores, right after the blocks are created."),
            new Feature("indexed_access_transformers", true, true,
                    "Look up the access transformer entries for a class in an index instead of scanning every entry of every mod for each class."),
            new Feature("indexed_zip_packs", true, true,
                    "Answer resource listings of zip resource packs from a sorted index instead of walking every zip entry for every query."),
            new Feature("parallel_mod_reload_hooks", true, true,
                    "Run the per-block-state work some mods do on the main thread during the resource reload on all cores (MoreCulling 1.0.10, Sophisticated Backpacks, Resourceful Lib 3.0.x)."),
            new Feature("libjf_supertype_index", true, true,
                    "LibJF: answer its supertype lookups from FML's scan instead of reading and transforming every supertype of every class it patches."),
            new Feature("loading_screen_mod_fixes", true, true,
                    "Drippy Loading Screen: use the fonts the game is already loading instead of loading them all a second time on the main thread. FancyMenu: decode all pre-loaded resources at once instead of one after another on the main thread."),
            new Feature("skip_noop_mod_work", true, true,
                    "Skip work of other mods that provably has no effect: DragonLib's pass over every baked model when nothing listens to it (with ModernFix's dynamic resources it bakes every model up front, one at a time); Ballistix's startup blast cache warm-up when its explosion cache is off (the results are thrown away); TACZ's backup and re-copy of a gun pack folder that still holds exactly its last copy from the same jar; JourneyMap's extraction of theme files that are already there with the same content."),
            new Feature("skip_loading_fade", true, true,
                    "Show the main menu as soon as startup loading is done, instead of holding the loading screen for a second and fading it out over another."),
            new Feature("batched_access_transformers", true, true,
                    "Merge each access transformer file into the entries it touches instead of copying and re-validating all entries loaded so far for every file (quadratic in the number of files)."),
            new Feature("parallel_mod_discovery", true, true,
                    "Open the jars of the mods folder on all cores during mod discovery (FML opens them one after another, each inside one global lock), and hand them to FML in its own order."),
            new Feature("early_start", true, true,
                    "Start opening the mods folder's jars and reading the class cache as soon as FML has found its service jars, while it is still creating the loading window and its services."),
            new Feature("parallel_jar_in_jar", true, true,
                    "Open the jars nested in mods ahead of time on all cores, use each one once, and close the copies of the same libraries FML does not select (it keeps all of them open, with their contents in memory)."),
            new Feature("parallel_mod_metadata", true, true,
                    "Parse mods.toml files, access transformers and the jar manifests Mixin asks for on other cores, when the jars are opened; FML and Mixin parse them one after another on the main thread (each mods.toml twice)."),
            new Feature("parallel_mixin_metadata", true, true,
                    "Read and parse mixin configs and refmaps, and work out the members of the classes mixins target, on other cores; Mixin does it on the main thread, searching every mod for each file."),
            new Feature("mod_service_fixes", true, true,
                    "Loader components of other mods: Crash Assistant starts its helper process on its own thread instead of holding up the launch; Sinytra Connector does not open every NeoForge mod again to see that it is not a Fabric mod; Jasione leaves an enum's own class alone (two threads using such an enum for the first time could wait for each other forever)."),
            new Feature("parallel_bootstrap_work", true, true,
                    "Build Minecraft's data fixers and preload the crash report classes on their own threads while the game bootstraps, instead of on the main thread before it."),
            new Feature("class_cache", true, true,
                    "Keep the result of transforming each class under <gameDir>/.argentum/classes and reuse it while the class, and everything that decided its transformation, is unchanged."),
            new Feature("class_cache_mixin", true, true,
                    "Also keep classes that mixins change (only when every Mixin extension and config plugin involved is known to have no other effects)."),
            new Feature("preload_classes", true, true,
                    "Load the classes a previous launch needed on idle cores ahead of time (without initializing them), so that the threads that need them do not wait."),
            new Feature("deferred_mod_work", true, true,
                    "Do per-block-state work of other mods when its result is first read instead of for every block state at startup: MoreCulling's face culling shapes (1.0.9 and 1.0.10, with ModernFix's dynamic resources)."),
            new Feature("shared_mod_model_work", true, true,
                    "Do other mods' whole-registry model work once instead of once per event or listener: ModernFix's model location index (built for two events), Puzzles Lib's set of top-level model locations."),
            new Feature("mod_runtime_fixes", true, true,
                    "Undo things other mods do that slow loading down without changing the result: Silicium's linking of BooleanOp's lambdas (called for every cell of every voxel shape merge) gets the JDK's lambdas back (needs class_cache); TACZ reads every cube of its gun models with Gson instances it creates for that cube, which then work out their reflective adapters again each time (the first instances are reused); Silicium works out which of ExtraSounds' sounds are the same on the registration thread (done aside)."),
            new Feature("shared_shape_answers", true, true,
                    "While block state caches are filled, answer what vanilla asks about a shape (is it a full block, does this face support something) once per shape object instead of once per block state: many states share few shapes."),
            new Feature("shared_block_shapes", true, true,
                    "Wall blocks: compute the shapes of all side combinations once per set of dimensions instead of once per wall block (every wall block joins the same voxel shapes in its constructor)."),
            new Feature("light_jit_while_loading", true, true,
                    "While the game loads, keep HotSpot from adding optimizing compiler threads, and until mods are constructed let it compile more lightly: the launch and the construction of mods run much code a little on all cores, where those threads and the bookkeeping for them cost more than they gain. Not done if the JVM's arguments choose compilers, or on a JVM that does not look as expected."),
            new Feature("large_metaspace_threshold", true, true,
                    "While the game loads, raise the amount of class data after which HotSpot looks for classes to unload (21 MB at first) to 1 GB: loading the classes of a large pack meets it a dozen times, each with pauses and a marking of the whole heap. Not done if the JVM's arguments set it, or on a JVM that does not look as expected."),
            new Feature("early_window_repair", true, true,
                    "When FML's early window has ended because it read FML's config while FML was loading that a second time (the game would crash when it takes the window over), set it up once more."),
            new Feature("ordered_dependents", false, true,
                    "Construct and set up a mod after the mods it declares as dependencies without an order (mods are loaded in parallel; some use the mods they build on in their constructor while those are still being constructed). Off by default since thread_safe_registrate covers the case that was seen (Create Aeronautics and Create); turn on if a pack loses registry entries during mod construction."),
            new Feature("thread_safe_registrate", true, true,
                    "Make Registrate (the registration library of Create and many other mods) safe to fill from several threads: its tables synchronized, and the name and creative tab a mod sets for its next entries kept per thread (also Create's own tab and tooltips). Mods are constructed in parallel, and a mod building on another one can fill that one's registrate from its own thread."),
            new Feature("boost_startup_threads", true, true,
                    "While the game loads, run the few threads everything else waits for (main, bootstrap, registration) at the operating system's highest thread priority, and threads of a low priority at the normal one (starved of processor time they hold up the JVM whenever it has to stop all threads for a moment); afterwards at their own again."),
            new Feature("fast_state_definitions", true, true,
                    "Combine the property values of blocks with plain loops instead of nested streams that copy a list for every combination."),
            new Feature("fast_shape_joins", true, true,
                    "Join voxel shapes with plain loops over bits instead of a callback for every cell of the result (mods build their blocks' shapes while they are constructed and registered)."),
            new Feature("indexed_mod_packs", true, true,
                    "Answer resource listings of mods' resource packs (one per mod jar) from a list of each jar's files under assets/ and data/, instead of walking the jar's directory tree through its union file system for every listing."),
            new Feature("parallel_resource_listing", true, true,
                    "List resources by file name ending (models, block states, textures, JSON data) on all cores, one namespace per task, and build the sorted result at once, instead of one namespace after another on one thread."),
            new Feature("parallel_model_parsing", true, true,
                    "With ModernFix's dynamic resources: read and parse the additional models mods register on all cores instead of one after another on the model loading thread."),
            new Feature("parallel_language_files", true, true,
                    "Read and parse language files on all cores instead of one after another on the render thread."),
            new Feature("fast_atlas_stitching", true, true,
                    "Look for the place of a sprite in its atlas from where the last sprite of the same size went, instead of asking every filled slot again for every sprite (quadratic in the number of sprites). Every sprite gets the place it always had."),
            new Feature("parallel_mip_levels", true, true,
                    "Make the mip levels of an atlas's sprites on all cores instead of one sprite after another in one task."),
            new Feature("plain_client_console", true, true,
                    "On the client, print log output to the console without setting up an interactive terminal (nothing reads console input on the client). When a launcher pipes the game's output, setting one up starts external processes to probe the console: about 1.5 s on the main thread. The console shows the same lines, without colors."),
            new Feature("drop_unwritten_log_events", true, true,
                    "Drop log messages at levels no configured log output writes (NeoForge's logging setup creates and queues every TRACE message of every mod, e.g. one per mod for every event, only to discard it on the logging thread). Nothing that would reach a log file or the console is lost."));

    // On NeoForge these are in the client config of the mod.
    private static final List<Feature> MODELS = List.of(
            new Feature("parallel_model_baking", true, true,
                    "Bake block and item models on all cores instead of one background thread. Turn off if a mod's custom model loader is not thread-safe (Minecraft 1.21.1 and 1.21.4)."),
            new Feature("parallel_model_loading", true, true,
                    "Parse block state definitions and load item models on all cores instead of one background thread (Minecraft 1.21.1)."),
            new Feature("shared_model_work_once", true, true,
                    "Load the dependencies and resolve the parents of a model shared by many block states once, not once per state (Minecraft 1.21.1)."));

    // About parts of NeoForge and Forge that Fabric does not have, or fixes for mods of those loaders.
    private static final Set<String> NOT_ON_FABRIC = Set.of("dist_cleaner_gate", "fast_scan", "fast_module_resolution", "indexed_module_resources", "event_bus_patch",
            "zip_tuning", "indexed_access_transformers", "batched_access_transformers", "parallel_mod_discovery", "parallel_jar_in_jar", "parallel_mod_metadata",
            "mod_service_fixes", "early_window_repair", "ordered_dependents", "thread_safe_registrate", "plain_client_console", "drop_unwritten_log_events",
            "parallel_mod_reload_hooks", "libjf_supertype_index", "loading_screen_mod_fixes", "skip_noop_mod_work", "deferred_mod_work", "shared_mod_model_work",
            "mod_runtime_fixes", "parallel_model_parsing", "indexed_mod_packs");

    private static final List<Feature> FORGE = List.of(
            new Feature("forge_plugin_gates", true, true,
                    "Skip Forge's launch plugins for events and event listeners, capability tokens, extensible enums and object holders for classes known to have none: they have every class parsed to look for them."));

    // About parts Forge for Minecraft 1.20.1 does not have or that are not made for it, or fixes for mods of NeoForge.
    private static final Set<String> NOT_ON_FORGE = Set.of("fast_scan", "event_bus_patch", "batched_access_transformers", "parallel_mod_discovery",
            "parallel_jar_in_jar", "parallel_mod_metadata", "mod_service_fixes", "ordered_dependents", "thread_safe_registrate",
            "parallel_mod_reload_hooks", "libjf_supertype_index", "loading_screen_mod_fixes", "skip_noop_mod_work", "deferred_mod_work", "shared_mod_model_work",
            "mod_runtime_fixes", "parallel_model_parsing", "indexed_mod_packs");

    private static final List<Feature> FEATURES = features(LoaderBackend.get().versionSuffix());

    private static List<Feature> features(String loader) {
        return switch (loader) {
            case "-fabric" -> Stream.concat(ALL.stream().filter(f -> !NOT_ON_FABRIC.contains(f.key())), MODELS.stream()).toList();
            case "-forge" -> Stream.concat(ALL.stream().filter(f -> !NOT_ON_FORGE.contains(f.key())), FORGE.stream()).toList();
            default -> ALL;
        };
    }

    public final boolean disabled;
    public final boolean distCleanerGate;
    public final boolean mixinGate;
    public final boolean verify;
    public final boolean timeline;
    public final boolean fastScan;
    public final boolean scanCache;
    public final boolean zipTuning;

    private final Map<String, Boolean> values;

    private LaunchConfig(boolean disabled, Map<String, Boolean> values) {
        this.disabled = disabled;
        this.values = Map.copyOf(values);
        this.distCleanerGate = feature("dist_cleaner_gate");
        this.mixinGate = feature("mixin_gate");
        this.verify = feature("verify");
        this.timeline = feature("startup_timeline");
        this.fastScan = feature("fast_scan");
        this.scanCache = feature("scan_cache");
        this.zipTuning = feature("zip_tuning");
    }

    public static LaunchConfig get() {
        LaunchConfig cfg = instance;
        if (cfg == null) {
            cfg = load();
        }
        return cfg;
    }

    private static volatile boolean refused;

    public static synchronized void refuse(String minecraftVersion) {
        if (!refused) {
            refused = true;
            instance = null;
            LOG.warn("Argentum does not support Minecraft {}: it does nothing in this game", minecraftVersion);
        }
    }

    public static boolean refused() {
        return refused;
    }

    public boolean feature(String key) {
        return values.getOrDefault(key, false);
    }

    public static synchronized LaunchConfig load() {
        if (instance != null) {
            return instance;
        }
        Map<String, Boolean> fileValues = new LinkedHashMap<>();
        for (Feature f : FEATURES) {
            fileValues.put(f.key(), f.def());
        }
        try {
            Path dir = LoaderBackend.get().configDir();
            if (dir != null) {
                Files.createDirectories(dir);
                Path file = dir.resolve(FILE_NAME);
                ConfigFile cfg = ConfigFile.read(file);
                migrate(cfg);
                for (Feature f : FEATURES) {
                    Boolean value = cfg.bool(f.key());
                    if (value == null) {
                        cfg.set(f.key(), Boolean.toString(f.def()), f.comment());
                    } else {
                        fileValues.put(f.key(), value);
                    }
                }
                cfg.save(file);
            }
        } catch (Throwable t) {
            LOG.warn("Could not read {}; using defaults", FILE_NAME, t);
        }
        boolean disabled = refused || prop("disable", false);
        Map<String, Boolean> effective = new LinkedHashMap<>();
        for (Feature f : FEATURES) {
            boolean value = prop(f.key(), fileValues.get(f.key()));
            effective.put(f.key(), value && !(disabled && f.optimization()));
        }
        LaunchConfig cfg = new LaunchConfig(disabled, effective);
        instance = cfg;
        LOG.info("Argentum config: disabled={} {}", disabled,
                effective.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(" ")));
        return cfg;
    }

    private static final int CONFIG_REVISION = 1;

    private static void migrate(ConfigFile cfg) {
        int revision = 0;
        try {
            String stored = cfg.get("config_revision");
            revision = stored == null ? 0 : Integer.parseInt(stored);
        } catch (NumberFormatException e) {
            // as if it were not there
        }
        if (revision < 1 && Boolean.TRUE.equals(cfg.bool("ordered_dependents"))) {
            cfg.set("ordered_dependents", "false", comment("ordered_dependents"));
            LOG.info("Argentum config: ordered_dependents is now off by default; set it to true again if a pack needs it");
        }
        if (revision < CONFIG_REVISION) {
            cfg.set("config_revision", Integer.toString(CONFIG_REVISION), "Which revision of Argentum's defaults this file was brought up to. Do not change.");
        }
    }

    private static String comment(String key) {
        return FEATURES.stream().filter(f -> f.key().equals(key)).findFirst().orElseThrow().comment();
    }

    private static boolean prop(String key, boolean def) {
        String v = System.getProperty("argentum." + key);
        if (v == null) {
            return def;
        }
        return switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes", "on" -> true;
            case "false", "0", "no", "off" -> false;
            default -> def;
        };
    }
}
