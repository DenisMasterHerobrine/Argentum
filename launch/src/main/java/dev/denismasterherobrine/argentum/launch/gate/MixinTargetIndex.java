package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;

public final class MixinTargetIndex {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");

    private record Snapshot(int registeredCount, int configCount, Set<String> targets, Set<String> mixinPackages) {}

    private final Class<?> transformerClass;
    private final MethodHandle processorGetter;
    private final MethodHandle configsGetter;
    private final MethodHandle pendingConfigsGetter;
    private final MethodHandle unhandledTargetsGetter;
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Snapshot snapshot;
    private volatile boolean broken;

    public MixinTargetIndex() throws Throwable {
        var lookup = Internals.lookup();
        Class<?> transformerClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinTransformer", MixinEnvironment.class);
        this.transformerClass = transformerClass;
        Class<?> processorClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinProcessor", MixinEnvironment.class);
        this.processorGetter = lookup.findGetter(transformerClass, "processor", processorClass);
        this.configsGetter = lookup.findGetter(processorClass, "configs", List.class);
        this.pendingConfigsGetter = lookup.findGetter(processorClass, "pendingConfigs", List.class);
        Class<?> configClass = Internals.classByName("org.spongepowered.asm.mixin.transformer.MixinConfig", MixinEnvironment.class);
        this.unhandledTargetsGetter = lookup.findVirtual(configClass, "getUnhandledTargets", MethodType.methodType(Set.class));
    }

    boolean isKnownUntargeted(String className) {
        return Boolean.FALSE.equals(claims(className));
    }

    private static final ThreadLocal<Boolean> SILENT = ThreadLocal.withInitial(() -> false);

    // Verify mode: Mixin decides itself while this runs.
    public static <T> T withoutIndex(java.util.function.Supplier<T> work) {
        SILENT.set(true);
        try {
            return work.get();
        } finally {
            SILENT.remove();
        }
    }

    // Whether Mixin or what a mod has put around it wants the class; null if this cannot tell.
    public Boolean claims(String className) {
        Set<String> wrapperTargets;
        try {
            wrapperTargets = MixinWrappers.interfaces(LoaderBackend.get().mixinTransformer());
        } catch (Throwable t) {
            wrapperTargets = null;
        }
        if (wrapperTargets == null) {
            return null;
        }
        Boolean own = ownClaims(className);
        if (Boolean.FALSE.equals(own) && !wrapperTargets.isEmpty() && ClassHierarchy.mayImplement(className.replace('.', '/'), wrapperTargets)) {
            return Boolean.TRUE;
        }
        return own;
    }

    // Whether Mixin itself wants the class; null if this cannot tell yet.
    public Boolean ownClaims(String className) {
        if (broken || SILENT.get()) {
            return null;
        }
        Snapshot snap = snapshot;
        try {
            if (snap == null || needsRefresh(snap)) {
                snap = refresh();
                if (snap == null) {
                    return null;
                }
            }
        } catch (Throwable t) {
            if (snapshot == null && !(t instanceof Error)) {
                notReady("Mixin is still being set up (" + t + ")");
                return null;
            }
            broken = true;
            LOG.warn("Mixin target index broken; mixin gate stays passive", t);
            return null;
        }
        if (snap.targets.contains(className)) {
            return Boolean.TRUE;
        }
        int dot = className.lastIndexOf('.');
        while (dot > 0) {
            if (snap.mixinPackages.contains(className.substring(0, dot))) {
                return Boolean.TRUE;
            }
            dot = className.lastIndexOf('.', dot - 1);
        }
        return Boolean.FALSE;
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
        Object transformer = MixinWrappers.unwrapped(MixinEnvironment.getCurrentEnvironment().getActiveTransformer());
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

    private volatile String lastReason;

    private void notReady(String reason) {
        if (!reason.equals(lastReason)) {
            lastReason = reason;
            LOG.info("Mixin target index not ready yet: {}", reason);
        }
    }

    private Snapshot refresh() throws Throwable {
        // Not waited for: this thread may be loading a class the other one needs for it.
        if (!refreshing.tryLock()) {
            return null;
        }
        try {
            return read();
        } finally {
            refreshing.unlock();
        }
    }

    private Snapshot read() throws Throwable {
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
