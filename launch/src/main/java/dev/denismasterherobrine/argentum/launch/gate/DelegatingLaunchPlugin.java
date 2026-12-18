package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.io.ModuleResourceIndex;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class DelegatingLaunchPlugin implements ILaunchPluginService {
    protected static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    protected static final EnumSet<Phase> NONE = EnumSet.noneOf(Phase.class);

    protected final ILaunchPluginService delegate;
    protected final boolean verify;
    private final AtomicLong skipped;
    private final AtomicLong delegated;
    private final AtomicLong rewrites;
    private final AtomicLong nanos;
    private volatile boolean enabled = true;

    protected DelegatingLaunchPlugin(ILaunchPluginService delegate, boolean verify, AtomicLong skipped, AtomicLong delegated, AtomicLong rewrites, AtomicLong nanos) {
        this.delegate = delegate;
        this.verify = verify;
        this.skipped = skipped;
        this.delegated = delegated;
        this.rewrites = rewrites;
        this.nanos = nanos;
    }

    protected abstract boolean canSkip(Type classType, String reason);

    protected void onSkipped(Type classType, String reason) {}

    public final ILaunchPluginService delegate() {
        return delegate;
    }

    public final void disable(String why) {
        if (enabled) {
            enabled = false;
            LOG.warn("Argentum gate '{}' disabled: {}", name(), why);
        }
    }

    public final boolean isEnabled() {
        return enabled;
    }

    @Override
    public String name() {
        return delegate.name();
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty) {
        return delegate.handlesClass(classType, isEmpty);
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty, String reason) {
        if (isEmpty || !enabled) {
            return delegate.handlesClass(classType, isEmpty, reason);
        }
        boolean skip;
        try {
            skip = canSkip(classType, reason);
        } catch (Throwable t) {
            disable("gate predicate threw " + t);
            return delegate.handlesClass(classType, isEmpty, reason);
        }
        if (skip && !verify) {
            skipped.incrementAndGet();
            onSkipped(classType, reason);
            return NONE;
        }
        delegated.incrementAndGet();
        return delegate.handlesClass(classType, isEmpty, reason);
    }

    @Override
    public int processClassWithFlags(Phase phase, ClassNode classNode, Type classType, String reason) {
        long start = System.nanoTime();
        int flags = delegate.processClassWithFlags(phase, classNode, classType, reason);
        nanos.addAndGet(System.nanoTime() - start);
        if (flags != ComputeFlags.NO_REWRITE) {
            rewrites.incrementAndGet();
            if (verify && enabled) {
                boolean wouldHaveSkipped;
                try {
                    wouldHaveSkipped = canSkip(classType, reason);
                } catch (Throwable t) {
                    wouldHaveSkipped = false;
                }
                if (wouldHaveSkipped) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: gate '{}' would have skipped {} (reason={}) but the plugin rewrote it (flags={})",
                            name(), classType.getClassName(), reason, flags);
                }
            }
        }
        return flags;
    }

    @Override
    public boolean processClass(Phase phase, ClassNode classNode, Type classType) {
        return delegate.processClass(phase, classNode, classType);
    }

    @Override
    public boolean processClass(Phase phase, ClassNode classNode, Type classType, String reason) {
        return delegate.processClass(phase, classNode, classType, reason);
    }

    @Override
    public void offerResource(Path resource, String name) {
        delegate.offerResource(resource, name);
    }

    @Override
    public void addResources(List<SecureJar> resources) {
        delegate.addResources(resources);
        onResourcesOffered();
    }

    protected void onResourcesOffered() {}

    @Override
    public void initializeLaunch(ITransformerLoader transformerLoader, NamedPath[] specialPaths) {
        LaunchConfig config = LaunchConfig.get();
        if (config.feature("indexed_module_resources")) {
            ModuleResourceIndex.install(Thread.currentThread().getContextClassLoader(), config.verify);
        }
        delegate.initializeLaunch(transformerLoader, specialPaths);
    }

    @Override
    public <T> T getExtension() {
        return delegate.getExtension();
    }

    @Override
    public void customAuditConsumer(String className, Consumer<String[]> auditDataAcceptor) {
        delegate.customAuditConsumer(className, auditDataAcceptor);
    }
}
