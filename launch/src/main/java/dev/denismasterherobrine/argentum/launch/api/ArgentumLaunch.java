package dev.denismasterherobrine.argentum.launch.api;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;

public final class ArgentumLaunch {
    private ArgentumLaunch() {}

    public static boolean isActive() {
        return true;
    }

    public static boolean isDisabled() {
        return LaunchConfig.get().disabled;
    }

    public static boolean feature(String key) {
        return LaunchConfig.get().feature(key);
    }

    public static boolean isStartupInProgress() {
        return LaunchConfig.get().timeline && !StartupTimeline.isReported();
    }

    public static void mark(String name) {
        StartupTimeline.mark(name);
    }

    public static boolean boost() {
        return dev.denismasterherobrine.argentum.launch.jvm.ThreadBoost.boost(Thread.currentThread());
    }

    public static void calm() {
        dev.denismasterherobrine.argentum.launch.jvm.ThreadBoost.calmCurrent();
    }

    public static void orderDependents() {
        LoaderBackend.get().orderDependents();
    }

    public static void modsConstructed() {
        dev.denismasterherobrine.argentum.launch.jvm.JvmPolicy.modsConstructed();
    }

    public static void finish(String finalMark) {
        dev.denismasterherobrine.argentum.launch.jvm.JvmPolicy.loaded();
        dev.denismasterherobrine.argentum.launch.jvm.ThreadBoost.calmAll();
        StartupTimeline.finish(finalMark);
        if (LaunchConfig.get().scanCache && !LaunchConfig.get().disabled) {
            LoaderBackend.get().afterStartup();
        }
    }

    public static String report() {
        return StartupTimeline.report();
    }

    public static java.util.stream.Stream<java.nio.file.Path> indexedPackFind(java.nio.file.Path start) {
        return LoaderBackend.get().indexedPackFind(start);
    }

    public static String[] packIndex(java.nio.file.Path packRoot) {
        return LoaderBackend.get().packIndex(packRoot);
    }

    public static boolean packFileAbsent(java.nio.file.Path packRoot, String relative) {
        return LoaderBackend.get().packFileAbsent(packRoot, relative);
    }

    public static boolean packPathAbsent(java.nio.file.Path path) {
        return LoaderBackend.get().packPathAbsent(path);
    }

    public static java.util.Map<String, java.util.Set<String>> mixinTargets() {
        java.util.Map<String, java.util.Set<String>> targets = new java.util.TreeMap<>();
        try {
            var l = dev.denismasterherobrine.argentum.launch.Internals.lookup();
            Object transformer = dev.denismasterherobrine.argentum.launch.gate.MixinWrappers.unwrapped(
                    org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().getActiveTransformer());
            ClassLoader cl = transformer.getClass().getClassLoader();
            Class<?> processorClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor", false, cl);
            Object processor = l.findGetter(transformer.getClass(), "processor", processorClass).invoke(transformer);
            for (Object config : (java.util.List<?>) l.findGetter(processorClass, "configs", java.util.List.class).invoke(processor)) {
                var c = (org.spongepowered.asm.mixin.extensibility.IMixinConfig) config;
                targets.computeIfAbsent(c.getName(), k -> new java.util.TreeSet<>()).addAll(c.getTargets());
            }
        } catch (Throwable t) {
            targets.put("unknown: " + t, java.util.Set.of());
        }
        return targets;
    }

    public static String classAbove(String internalName) {
        String[] supers = dev.denismasterherobrine.argentum.launch.index.ClassHierarchy.supertypes(internalName);
        return supers == null || supers.length == 0 ? null : supers[0];
    }

    public static void verifyPackFind(java.nio.file.Path start, java.util.List<java.nio.file.Path> indexed, java.util.List<java.nio.file.Path> walked) {
        LoaderBackend.get().verifyPackFind(start, indexed, walked);
    }
}
