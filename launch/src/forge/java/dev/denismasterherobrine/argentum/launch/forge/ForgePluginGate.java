package dev.denismasterherobrine.argentum.launch.forge;

import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ModLauncherClassCache;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.DelegatingLaunchPlugin;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.objectweb.asm.Type;

// Four of Forge's plugins have every class parsed to look for something few classes have; the event bus's also loads the class above each to see whether
// it is an event. A fifth looks through all access transformers for each class.
final class ForgePluginGate extends DelegatingLaunchPlugin {
    private static final String CAPABILITY_TOKEN = "net/minecraftforge/common/capabilities/CapabilityToken";
    private static final String EXTENSIBLE_ENUM = "net/minecraftforge/common/IExtensibleEnum";
    private static final AtomicLong SKIPPED = new AtomicLong();
    private static final AtomicLong ASKED = new AtomicLong();
    private static final AtomicLong REWRITES = new AtomicLong();
    private static final AtomicLong NANOS = new AtomicLong();

    // True only if the plugin is known to leave the class as it is.
    private final Predicate<String> leaves;

    private ForgePluginGate(ILaunchPluginService plugin, boolean verify, Predicate<String> leaves) {
        super(plugin, verify, SKIPPED, ASKED, REWRITES, NANOS);
        this.leaves = leaves;
    }

    static void install(LaunchConfig config) {
        try {
            Object handler = Internals.getField(Launcher.INSTANCE, Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            @SuppressWarnings("unchecked")
            Map<String, ILaunchPluginService> plugins = (Map<String, ILaunchPluginService>) Internals.getField(handler, LaunchPluginHandler.class, "plugins", Map.class);
            if (config.feature("forge_plugin_gates")) {
                put(plugins, "capability_token_subclass", config, name -> !name.equals(CAPABILITY_TOKEN) && !isA(name, CAPABILITY_TOKEN, true));
                put(plugins, "eventbus", config, name -> ClassHierarchy.supertypes(name) != null && !ForgeScans.SUBSCRIBERS.contains(name)
                        && !ClassHierarchy.mayExtend(name, ModLauncherClassCache.FORGE_EVENT));
                put(plugins, "runtime_enum_extender", config, name -> !isA(name, EXTENSIBLE_ENUM, true));
                // Vanilla's holder classes are not annotated: Forge has them in a list of its own.
                put(plugins, "object_holder_definalize", config, name -> !name.startsWith("net/minecraft/") && ClassHierarchy.supertypes(name) != null
                        && !ForgeScans.OBJECT_HOLDERS.contains(name));
            }
            if (config.feature("indexed_access_transformers")) {
                put(plugins, "accesstransformer", config, name -> Boolean.FALSE.equals(AccessTransformers.has(name)));
            }
            StartupTimeline.addSection(ForgePluginGate::report);
        } catch (Throwable t) {
            LOG.warn("Forge's launch plugins could not be gated; they see every class", t);
        }
    }

    private static void put(Map<String, ILaunchPluginService> plugins, String name, LaunchConfig config, Predicate<String> leaves) {
        ILaunchPluginService plugin = plugins.get(name);
        if (plugin != null && !(plugin instanceof DelegatingLaunchPlugin)) {
            plugins.put(name, new ForgePluginGate(plugin, config.verify, leaves));
        }
    }

    // Declared by the class itself; unknown if the class is not indexed.
    private static boolean isA(String name, String supertype, boolean unknown) {
        String[] supers = ClassHierarchy.supertypes(name);
        if (supers == null) {
            return unknown;
        }
        for (String s : supers) {
            if (s.equals(supertype)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean canSkip(Type classType, String reason) {
        return leaves.test(classType.getInternalName());
    }

    private static String report() {
        StringBuilder sb = new StringBuilder("Forge's launch plugins\n");
        StartupTimeline.row(sb, "questions answered without them", SKIPPED.get());
        StartupTimeline.row(sb, "passed on", ASKED.get());
        StartupTimeline.row(sb, "actual rewrites", REWRITES.get());
        return sb.toString();
    }
}
