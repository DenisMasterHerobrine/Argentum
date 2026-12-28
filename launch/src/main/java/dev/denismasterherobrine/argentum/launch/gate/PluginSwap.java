package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.patch.MixinTransformerPatch;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.IClassProcessor;
import org.spongepowered.asm.launch.MixinLaunchPluginLegacy;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.modlauncher.MixinServiceModLauncher;
import org.spongepowered.asm.service.modlauncher.MixinTransformationHandler;
import org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker;

public final class PluginSwap {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String DIST_CLEANER = "runtimedistcleaner";
    private static final String MIXIN = "mixin";

    private PluginSwap() {}

    public static void registerLaunchHook(LaunchConfig config) {
        if (config.disabled || !(config.feature("class_cache") || config.feature("preload_classes") || config.feature("drop_unwritten_log_events"))
                || !Internals.available()) {
            return;
        }
        try {
            Object handler = Internals.getField(Launcher.INSTANCE, Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            @SuppressWarnings("unchecked")
            Map<String, ILaunchPluginService> plugins = (Map<String, ILaunchPluginService>) Internals.getField(handler, LaunchPluginHandler.class, "plugins", Map.class);
            plugins.putIfAbsent(dev.denismasterherobrine.argentum.launch.cache.CacheLaunchPlugin.NAME, new dev.denismasterherobrine.argentum.launch.cache.CacheLaunchPlugin());
        } catch (Throwable t) {
            LOG.warn("Could not register Argentum's launch plugin; class cache and preloading are off", t);
        }
    }

    public static void install(LaunchConfig config) {
        if (!config.distCleanerGate && !config.mixinGate) {
            return;
        }
        if (!Internals.available()) {
            LOG.warn("Cannot reach loader internals; launch plugin gates disabled", Internals.initFailure());
            return;
        }
        Map<String, ILaunchPluginService> plugins;
        try {
            Object handler = Internals.getField(Launcher.INSTANCE, Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            @SuppressWarnings("unchecked")
            Map<String, ILaunchPluginService> map = (Map<String, ILaunchPluginService>) Internals.getField(handler, LaunchPluginHandler.class, "plugins", Map.class);
            plugins = map;
        } catch (Throwable t) {
            LOG.warn("ModLauncher internals do not match expectations; launch plugin gates disabled", t);
            return;
        }
        if (config.distCleanerGate) {
            installDistCleanerGate(plugins, config);
        }
        if (config.mixinGate) {
            installMixinGate(plugins, config);
        }
    }

    private static void installDistCleanerGate(Map<String, ILaunchPluginService> plugins, LaunchConfig config) {
        ILaunchPluginService original = plugins.get(DIST_CLEANER);
        if (original == null) {
            LOG.warn("Launch plugin '{}' not found; its gate is disabled", DIST_CLEANER);
            return;
        }
        if (original instanceof DelegatingLaunchPlugin) {
            return;
        }
        plugins.put(DIST_CLEANER, new DistCleanerGate(original, config.verify));
        LOG.info("Installed Argentum gate in front of launch plugin '{}' ({})", DIST_CLEANER, original.getClass().getName());
    }

    private static void installMixinGate(Map<String, ILaunchPluginService> plugins, LaunchConfig config) {
        ILaunchPluginService plugin = plugins.get(MIXIN);
        if (!(plugin instanceof MixinLaunchPluginLegacy)) {
            LOG.warn("Mixin launch plugin is {}; mixin gate disabled", plugin == null ? "missing" : plugin.getClass().getName());
            return;
        }
        try {
            Object svc = MixinService.getService();
            if (!(svc instanceof MixinServiceModLauncher service)) {
                LOG.warn("Unexpected Mixin service {}; mixin gate disabled", svc.getClass().getName());
                return;
            }
            var lookup = Internals.lookup();
            Object currentHandler = lookup.findVirtual(MixinServiceModLauncher.class, "getTransformationHandler", MethodType.methodType(MixinTransformationHandler.class)).invoke(service);
            Object currentTracker = service.getClassTracker();
            if (currentHandler instanceof GatedTransformationHandler) {
                return;
            }
            MixinTargetIndex index = new MixinTargetIndex();
            MixinTransformerPatch.claims(index::ownClaims);
            GatedTransformationHandler handler = new GatedTransformationHandler(index, config.verify, config.feature("class_cache") && config.feature("class_cache_mixin"));
            GatedClassTracker tracker = new GatedClassTracker(index, config.verify);
            // Mixin already handed its state to the original handler: carry it over.
            for (java.lang.reflect.Field f : MixinTransformationHandler.class.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Object value = lookup.findGetter(MixinTransformationHandler.class, f.getName(), f.getType()).invoke(currentHandler);
                lookup.findSetter(MixinTransformationHandler.class, f.getName(), f.getType()).invoke(handler, value);
            }
            lookup.findSetter(MixinServiceModLauncher.class, "transformationHandler", MixinTransformationHandler.class).invoke(service, handler);
            lookup.findSetter(MixinServiceModLauncher.class, "classTracker", ModLauncherClassTracker.class).invoke(service, tracker);
            @SuppressWarnings("unchecked")
            List<IClassProcessor> processors = (List<IClassProcessor>) Internals.getField(plugin, MixinLaunchPluginLegacy.class, "processors", List.class);
            int swapped = 0;
            synchronized (processors) {
                for (int i = 0; i < processors.size(); i++) {
                    IClassProcessor p = processors.get(i);
                    if (p == currentHandler) {
                        processors.set(i, handler);
                        swapped++;
                    } else if (p == currentTracker) {
                        processors.set(i, tracker);
                        swapped++;
                    }
                }
            }
            GatedMixinPlugin gated = new GatedMixinPlugin();
            Internals.copyFields(plugin, gated, plugin.getClass(), ILaunchPluginService.class);
            List<IClassProcessor> live = new java.util.concurrent.CopyOnWriteArrayList<>(processors);
            Internals.setField(gated, MixinLaunchPluginLegacy.class.getDeclaredField("processors"), live);
            gated.setLiveProcessors(live);
            plugins.put(MIXIN, gated);
            lookup.findSetter(MixinServiceModLauncher.class, "bytecodeProvider", org.spongepowered.asm.service.IClassBytecodeProvider.class).invoke(service, gated);
            LOG.info("Installed Argentum gate inside the Mixin launch plugin ({} of 2 processors replaced, plugin replaced by {})", swapped, gated.getClass().getSimpleName());
        } catch (Throwable t) {
            LOG.warn("Mixin internals do not match expectations; mixin gate disabled", t);
        }
    }
}
