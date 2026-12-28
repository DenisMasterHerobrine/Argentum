package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.api.NamedPath;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.io.ModuleResourceIndex;
import java.io.IOException;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.IClassProcessor;
import org.spongepowered.asm.launch.MixinLaunchPlugin;
import org.spongepowered.asm.launch.Phases;

public final class GatedMixinPlugin extends MixinLaunchPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private volatile List<IClassProcessor> liveProcessors = List.of();
    private volatile MixinPrefetch prefetch;

    void setLiveProcessors(List<IClassProcessor> processors) {
        this.liveProcessors = processors;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initializeLaunch(ITransformerLoader transformerLoader, NamedPath[] specialPaths) {
        LaunchConfig config = LaunchConfig.get();
        if (config.feature("indexed_module_resources")) {
            ModuleResourceIndex.install(Thread.currentThread().getContextClassLoader(), config.verify);
        }
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> type = Class.forName("cpw.mods.cl.ModuleClassLoader", false, loader.getClass().getClassLoader());
            ClassHierarchy.gamePackages(((Map<String, ?>) Internals.getField(loader, type, "packageLookup", Map.class)).keySet());
        } catch (Throwable t) {
            LOG.debug("The game's packages are not known; more classes than necessary go to Mixin", t);
        }
        MixinAhead.start(config);
        super.initializeLaunch(transformerLoader, specialPaths);
        dev.denismasterherobrine.argentum.launch.cache.ModLauncherClassCache.install(Thread.currentThread().getContextClassLoader());
        if (config.feature("prefetch_mixin_classes")) {
            prefetch = MixinPrefetch.start(transformerLoader::buildTransformedClassNodeFor, config.verify);
        }
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void addResources(List resources) {
        MixinContainers.fill(resources);
        super.addResources(resources);
    }

    // Mixin 0.8.5 asks here; later versions come from here to the method below.
    @Override
    public ClassNode getClassNode(String name, boolean runTransformers) throws ClassNotFoundException, IOException {
        MixinPrefetch p = MixinPrefetch.SAYS_HOW || !runTransformers ? null : prefetch;
        ClassNode node = p == null ? null : p.take(name);
        return node != null ? node : super.getClassNode(name, runTransformers);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws ClassNotFoundException, IOException {
        MixinPrefetch p = prefetch;
        if (p != null && runTransformers) {
            ClassNode node = p.take(name, readerFlags);
            if (node != null) {
                return node;
            }
        }
        ClassNode supertypesOnly = LibJfSupertypes.lookup(name, runTransformers, readerFlags);
        if (supertypesOnly != null) {
            if (!LaunchConfig.get().verify) {
                return supertypesOnly;
            }
            ClassNode real = super.getClassNode(name, runTransformers, readerFlags);
            LibJfSupertypes.verify(name, supertypesOnly, real);
            return real;
        }
        return super.getClassNode(name, runTransformers, readerFlags);
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty, String reason) {
        if (NAME.equals(reason) || MixinPrefetch.onWorker()) {
            return Phases.NONE;
        }
        EnumSet<Phase> phases = null;
        for (IClassProcessor processor : liveProcessors) {
            EnumSet<Phase> vote = processor.handlesClass(classType, isEmpty, reason);
            if (vote != null && !vote.isEmpty()) {
                if (phases == null) {
                    phases = EnumSet.noneOf(Phase.class);
                }
                phases.addAll(vote);
            }
        }
        return phases == null ? Phases.NONE : phases;
    }

    @Override
    public boolean processClass(Phase phase, ClassNode classNode, Type classType, String reason) {
        boolean processed = false;
        for (IClassProcessor processor : liveProcessors) {
            processed |= processor.processClass(phase, classNode, classType, reason);
        }
        MixinPrefetch p = prefetch;
        if (p != null && phase == Phase.AFTER && ITransformerActivity.CLASSLOADING_REASON.equals(reason) && p.prepared()) {
            prefetch = null;
            p.finish();
        }
        return processed;
    }
}
