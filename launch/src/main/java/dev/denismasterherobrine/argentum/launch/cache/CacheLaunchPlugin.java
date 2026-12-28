package dev.denismasterherobrine.argentum.launch.cache;

import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import java.util.EnumSet;
import org.objectweb.asm.Type;

public final class CacheLaunchPlugin implements ILaunchPluginService {
    public static final String NAME = "argentum_class_cache";
    private static final EnumSet<Phase> NONE = EnumSet.noneOf(Phase.class);

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty) {
        return NONE;
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty, String reason) {
        return NONE;
    }

    @Override
    public void initializeLaunch(ITransformerLoader transformerLoader, NamedPath[] specialPaths) {
        dev.denismasterherobrine.argentum.launch.diag.UnwrittenLogLevels.install(dev.denismasterherobrine.argentum.launch.LaunchConfig.get());
        ClassLoader gameLoader = Thread.currentThread().getContextClassLoader();
        ModLauncherClassCache.install(gameLoader);
        ClassPreloader.start(gameLoader);
    }
}
