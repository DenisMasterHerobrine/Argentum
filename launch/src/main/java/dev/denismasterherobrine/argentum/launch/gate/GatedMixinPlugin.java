package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.api.NamedPath;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.io.ModuleResourceIndex;
import java.io.IOException;
import java.util.EnumSet;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.IClassProcessor;
import org.spongepowered.asm.launch.MixinLaunchPlugin;
import org.spongepowered.asm.launch.Phases;

public final class GatedMixinPlugin extends MixinLaunchPlugin {
    private volatile List<IClassProcessor> liveProcessors = List.of();
    private volatile MixinPrefetch prefetch;

    void setLiveProcessors(List<IClassProcessor> processors) {
        this.liveProcessors = processors;
    }

    @Override
    public void initializeLaunch(ITransformerLoader transformerLoader, NamedPath[] specialPaths) {
        LaunchConfig config = LaunchConfig.get();
        if (config.feature("indexed_module_resources")) {
            ModuleResourceIndex.install(Thread.currentThread().getContextClassLoader(), config.verify);
        }
        MixinAhead.start(config);
        super.initializeLaunch(transformerLoader, specialPaths);
        dev.denismasterherobrine.argentum.launch.cache.ClassCache.install(Thread.currentThread().getContextClassLoader());
        if (config.feature("prefetch_mixin_classes")) {
            prefetch = MixinPrefetch.start(transformerLoader, config.verify);
        }
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void addResources(List resources) {
        MixinContainers.fill(resources);
        super.addResources(resources);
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
