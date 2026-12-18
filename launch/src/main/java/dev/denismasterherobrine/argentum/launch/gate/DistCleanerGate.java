package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.ClassIndex;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.io.ZipFsTuner;
import org.objectweb.asm.Type;

public final class DistCleanerGate extends DelegatingLaunchPlugin {
    public DistCleanerGate(ILaunchPluginService delegate, boolean verify) {
        super(delegate, verify, StartupTimeline.DIST_SKIPPED, StartupTimeline.DIST_DELEGATED, StartupTimeline.DIST_REWRITES, StartupTimeline.DIST_NANOS);
    }

    @Override
    protected boolean canSkip(Type classType, String reason) {
        StartupTimeline.CLASSES_SEEN.incrementAndGet();
        return Boolean.FALSE.equals(ClassIndex.needsDistCleaning(classType.getInternalName()));
    }

    @Override
    protected void onResourcesOffered() {
        ZipFsTuner.tuneAll();
        ScanIndexer.startOnce();
    }
}
