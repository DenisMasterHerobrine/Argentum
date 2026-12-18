package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.modlauncher.MixinServiceModLauncher;
import org.spongepowered.asm.service.modlauncher.MixinTransformationHandler;
import org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker;

final class MixinTargetIndex {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");

    private record Snapshot(int registeredCount, int configCount, Set<String> targets, Set<String> mixinPackages) {}

    private final MixinServiceModLauncher service;
    private final Class<?> transformerClass;
    private final MethodHandle transformationHandlerGetter;
    private final MethodHandle transformerGetter;
    private final MethodHandle processorGetter;
    private final MethodHandle configsGetter;
    private final MethodHandle pendingConfigsGetter;
    private final MethodHandle unhandledTargetsGetter;
    private volatile Snapshot snapshot;
    private volatile boolean broken;

    MixinTargetIndex() throws Throwable {
        Object svc = MixinService.getService();
        if (!(svc instanceof MixinServiceModLauncher ml)) {
            throw new IllegalStateException("Unexpected Mixin service " + svc.getClass().getName());
        }
        this.service = ml;
        var lookup = Internals.lookup();
        this.transformationHandlerGetter = lookup.findGetter(MixinServiceModLauncher.class, "transformationHandler", MixinTransformationHandler.class);
        Class<?> transformerClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinTransformer", MixinEnvironment.class);
        this.transformerClass = transformerClass;
        this.transformerGetter = lookup.findGetter(MixinTransformationHandler.class, "transformer",
                Internals.classByName("org.spongepowered.asm.mixin.transformer.IMixinTransformer", MixinEnvironment.class));
        Class<?> processorClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinProcessor", MixinEnvironment.class);
        this.processorGetter = lookup.findGetter(transformerClass, "processor", processorClass);
        this.configsGetter = lookup.findGetter(processorClass, "configs", List.class);
        this.pendingConfigsGetter = lookup.findGetter(processorClass, "pendingConfigs", List.class);
        Class<?> configClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinConfig", MixinEnvironment.class);
        this.unhandledTargetsGetter = lookup.findVirtual(configClass, "getUnhandledTargets", MethodType.methodType(Set.class));
    }

    ModLauncherClassTracker classTracker() {
        return service.getClassTracker() instanceof ModLauncherClassTracker t ? t : null;
    }

    boolean isKnownUntargeted(String className) {
        if (broken) {
            return false;
        }
        Snapshot snap = snapshot;
        try {
            if (!stockTransformer()) {
                return false;
            }
            if (snap == null || needsRefresh(snap)) {
                snap = refresh();
                if (snap == null) {
                    return false;
                }
            }
        } catch (Throwable t) {
            if (snapshot == null && !(t instanceof Error)) {
                notReady("Mixin is still being set up (" + t + ")");
                return false;
            }
            broken = true;
            LOG.warn("Mixin target index broken; mixin gate stays passive", t);
            return false;
        }
        if (snap.targets.contains(className)) {
            return false;
        }
        Set<String> wrapperTargets = this.wrapperInterfaceTargets;
        if (!wrapperTargets.isEmpty() && ClassHierarchy.mayImplement(className.replace('.', '/'), wrapperTargets)) {
            return false;
        }
        int dot = className.lastIndexOf('.');
        while (dot > 0) {
            if (snap.mixinPackages.contains(className.substring(0, dot))) {
                return false;
            }
            dot = className.lastIndexOf('.', dot - 1);
        }
        return true;
    }

    private volatile Object handler;
    private volatile Object knownWrapper;
    private volatile Set<String> wrapperInterfaceTargets = Set.of();

    private static final String LIBJF_TRANSFORMER = "io.gitlab.jfronny.libjf.unsafe.asm.AsmTransformer";
    private static final String LIBJF_INTERFACE_PATCH = "io.gitlab.jfronny.libjf.unsafe.asm.patch.targeting.InterfaceImplTargetPatch";

    private boolean stockTransformer() throws Throwable {
        Object h = handler;
        if (h == null) {
            h = transformationHandlerGetter.invoke(service);
            handler = h;
        }
        Object t = transformerGetter.invoke(h);
        if (t == null || t.getClass() == transformerClass || t == knownWrapper) {
            return true;
        }
        Set<String> libjf = libjfInterfaceTargets(t);
        if (libjf != null) {
            wrapperInterfaceTargets = libjf;
            knownWrapper = t;
            LOG.info("Mixin's transformer is wrapped by LibJF; its patches target implementations of {}, which the mixin gate always passes on", libjf);
            return true;
        }
        broken = true;
        LOG.info("Mixin's transformer is wrapped by {}, which may transform any class; the mixin gate stays passive", t.getClass().getName());
        return false;
    }

    private Set<String> libjfInterfaceTargets(Object wrapper) {
        try {
            Class<?> c = wrapper.getClass();
            if (!c.getName().equals(LIBJF_TRANSFORMER)) {
                return null;
            }
            var lookup = Internals.lookup();
            Object delegate = lookup.findGetter(c, "delegate", Internals.classByName("org.spongepowered.asm.mixin.transformer.IMixinTransformer", MixinEnvironment.class)).invoke(wrapper);
            if (delegate == null || delegate.getClass() != transformerClass) {
                return null;
            }
            Set<?> configs = (Set<?>) lookup.findGetter(c, "asmConfigs", Set.class).invoke(wrapper);
            if (configs == null) {
                return null;
            }
            Set<String> targets = new HashSet<>();
            for (Object config : configs) {
                Set<?> patches = (Set<?>) lookup.findVirtual(config.getClass(), "getPatches", MethodType.methodType(Set.class)).invoke(config);
                for (Object patch : patches) {
                    if (!patch.getClass().getName().equals(LIBJF_INTERFACE_PATCH)) {
                        LOG.info("LibJF patch {} is not an interface-targeted patch", patch.getClass().getName());
                        return null;
                    }
                    String itf = (String) lookup.findGetter(patch.getClass(), "targetInterface", String.class).invoke(patch);
                    if (itf == null) {
                        return null;
                    }
                    targets.add(itf.replace('.', '/'));
                }
            }
            return Set.copyOf(targets);
        } catch (Throwable t) {
            LOG.info("Could not inspect LibJF's transformer: {}", t.toString());
            return null;
        }
    }

    private boolean needsRefresh(Snapshot snap) throws Throwable {
        // A config registered since the snapshot may target anything.
        if (Mixins.getConfigs().size() != snap.registeredCount) {
            return true;
        }
        List<?> configs = configs();
        return configs == null || configs.size() != snap.configCount;
    }

    private Object activeTransformer() {
        Object transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
        if (transformer == null) {
            notReady("transformer not created");
            return null;
        }
        if (!transformerClass.isInstance(transformer)) {
            notReady("unexpected transformer class " + transformer.getClass().getName());
            return null;
        }
        return transformer;
    }

    private List<?> configs() throws Throwable {
        Object transformer = activeTransformer();
        if (transformer == null) return null;
        Object processor = processorGetter.invoke(transformer);
        if (processor == null) {
            notReady("transformer being created");
            return null;
        }
        return (List<?>) configsGetter.invoke(processor);
    }

    private List<?> pendingConfigs() throws Throwable {
        Object transformer = activeTransformer();
        if (transformer == null) return List.of();
        Object processor = processorGetter.invoke(transformer);
        return processor == null ? List.of() : (List<?>) pendingConfigsGetter.invoke(processor);
    }

    private String lastReason;

    private void notReady(String reason) {
        if (!reason.equals(lastReason)) {
            lastReason = reason;
            LOG.info("Mixin target index not ready yet: {}", reason);
        }
    }

    private synchronized Snapshot refresh() throws Throwable {
        int registered = Mixins.getConfigs().size();
        List<?> configs = configs();
        if (configs == null || configs.isEmpty()) {
            if (configs != null) notReady("no configs selected");
            return null;
        }
        Snapshot current = snapshot;
        if (current != null && current.configCount == configs.size() && current.registeredCount == registered) {
            return current;
        }
        if (MixinEnvironment.getCurrentEnvironment().getPhase() != MixinEnvironment.Phase.DEFAULT) {
            notReady("phase " + MixinEnvironment.getCurrentEnvironment().getPhase());
            return null;
        }
        if (!pendingConfigs().isEmpty()) {
            notReady(pendingConfigs().size() + " pending configs");
            return null;
        }
        if (Mixins.getUnvisitedCount() > 0) {
            notReady(Mixins.getUnvisitedCount() + " unvisited configs");
            return null;
        }
        Set<String> targets = new HashSet<>(4096);
        Set<String> packages = new HashSet<>();
        for (Object o : List.copyOf(configs)) {
            IMixinConfig config = (IMixinConfig) o;
            addTargets(targets, config.getTargets());
            @SuppressWarnings("unchecked")
            Set<String> unhandled = (Set<String>) unhandledTargetsGetter.invoke(o);
            addTargets(targets, unhandled);
            String pkg = config.getMixinPackage();
            if (pkg != null && !pkg.isEmpty()) {
                packages.add(pkg.endsWith(".") ? pkg.substring(0, pkg.length() - 1) : pkg);
            }
        }
        Set<String> nestHosts = nestHosts();
        if (nestHosts != null) {
            addTargets(targets, nestHosts);
        } else {
            for (String target : List.copyOf(targets)) {
                int dollar = target.indexOf('$', target.lastIndexOf('.') + 1);
                if (dollar > 0) {
                    targets.add(target.substring(0, dollar));
                }
            }
        }
        Snapshot snap = new Snapshot(registered, configs.size(), Set.copyOf(targets), Set.copyOf(packages));
        snapshot = snap;
        LOG.info("Mixin target index: {} configs, {} target classes, {} mixin packages", snap.configCount, snap.targets.size(), snap.mixinPackages.size());
        return snap;
    }

    private Set<String> nestHosts() {
        try {
            Object transformer = activeTransformer();
            if (transformer == null) {
                return null;
            }
            var lookup = Internals.lookup();
            Class<?> coprocessor = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinCoprocessorNestHost", MixinEnvironment.class);
            Object nestHost = lookup.findGetter(transformerClass, "nestHostCoprocessor", coprocessor).invoke(transformer);
            @SuppressWarnings("unchecked")
            java.util.Map<String, ?> hosts = (java.util.Map<String, ?>) lookup.findGetter(coprocessor, "nestHosts", java.util.Map.class).invoke(nestHost);
            return Set.copyOf(hosts.keySet());
        } catch (Throwable t) {
            LOG.debug("Mixin's nest hosts not readable", t);
            return null;
        }
    }

    private static void addTargets(Set<String> into, Set<String> names) {
        if (names == null) return;
        for (String n : names) {
            into.add(n.replace('/', '.'));
        }
    }
}
