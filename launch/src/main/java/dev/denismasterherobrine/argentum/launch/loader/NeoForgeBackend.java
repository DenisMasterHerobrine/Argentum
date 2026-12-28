package dev.denismasterherobrine.argentum.launch.loader;

import dev.denismasterherobrine.argentum.launch.index.NeoForgeScans;
import dev.denismasterherobrine.argentum.launch.patch.EventBusLockHelperPatch;
import dev.denismasterherobrine.argentum.launch.scan.ScanCache;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.IOrderedProvider;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

// What both generations of NeoForge's loader have in common.
public abstract class NeoForgeBackend extends LoaderBackend {
    // Null if this loader's part could not be started: then nothing is optimized.
    public static NeoForgeBackend neoForge() {
        return get() instanceof NeoForgeBackend backend ? backend : null;
    }

    public abstract String minecraftVersion(ILaunchContext context);

    public abstract List<Path> outerJars();

    public abstract void offerMod(Path outer, String entry, IModFileCandidateLocator self, IDiscoveryPipeline pipeline) throws Exception;

    public abstract Dist dist();

    // Null while the loader does not have it.
    public abstract LoadingModList modList();

    public void beforeDiscovery(IModFileCandidateLocator self, ILaunchContext context, IDiscoveryPipeline pipeline) {}

    public void scanDependencies(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {}

    public IModFile readModFile(IModFileReader self, Object jarContents, ModFileDiscoveryAttributes attributes) {
        return null;
    }

    public int locatorPriority() {
        return IOrderedProvider.DEFAULT_PRIORITY;
    }

    @Override
    public final Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public final Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public final Path modsDir() {
        return FMLPaths.MODSDIR.get();
    }

    @Override
    public final boolean dedicatedServer() {
        return dist().isDedicatedServer();
    }

    @Override
    public final List<LoadedMod> mods() {
        LoadingModList list = modList();
        return list == null ? List.of() : list.getMods().stream().map(mod -> new LoadedMod(mod.getModId(), mod.getVersion().toString())).toList();
    }

    @Override
    public final Predicate<String> belowGame(ClassLoader gameLoader) throws Throwable {
        return ModuleLoaders.belowGame(gameLoader);
    }

    @Override
    public final String indexClasses() throws Exception {
        return NeoForgeScans.index(this);
    }

    @Override
    public final void patchOwnLibraries() {
        EventBusLockHelperPatch.apply();
    }

    @Override
    public final void afterStartup() {
        ScanCache.pruneStaleAsync();
    }
}
