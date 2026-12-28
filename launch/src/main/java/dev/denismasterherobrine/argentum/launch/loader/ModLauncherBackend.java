package dev.denismasterherobrine.argentum.launch.loader;

import cpw.mods.jarhandling.JarContents;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.discovery.EarlyJars;
import dev.denismasterherobrine.argentum.launch.discovery.ParallelModsFolderLocator;
import dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler;
import dev.denismasterherobrine.argentum.launch.io.ModPackIndex;
import dev.denismasterherobrine.argentum.launch.layer.GameLayerBuilder;
import dev.denismasterherobrine.argentum.launch.layer.ModOrder;
import dev.denismasterherobrine.argentum.launch.patch.AccessTransformerIndex;
import dev.denismasterherobrine.argentum.launch.patch.EarlyWindowRepair;
import dev.denismasterherobrine.argentum.launch.patch.ServiceModPatches;
import dev.denismasterherobrine.argentum.launch.scan.CachedModFileReader;
import dev.denismasterherobrine.argentum.launch.scan.MinecraftScanCache;
import dev.denismasterherobrine.argentum.launch.scan.PreparedToml;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.ImmediateWindowHandler;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.ModDirTransformerDiscoverer;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.earlywindow.ImmediateWindowProvider;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModLauncherBackend extends NeoForgeBackend implements OnModLauncher {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/locator");

    @Override
    public String name() {
        return "ModLauncher";
    }

    @Override
    public String minecraftVersion(ILaunchContext context) {
        try {
            return FMLLoader.versionInfo().mcVersion();
        } catch (RuntimeException e) {
            return null; // not known yet
        }
    }

    @Override
    public Dist dist() {
        return FMLLoader.getDist();
    }

    @Override
    public LoadingModList modList() {
        return FMLLoader.getLoadingModList();
    }

    @Override
    public List<ModuleLayer> layers() {
        IModuleLayerManager manager = Launcher.INSTANCE.findLayerManager().orElse(null);
        if (manager == null) {
            return List.of();
        }
        List<ModuleLayer> layers = new ArrayList<>();
        for (IModuleLayerManager.Layer which : IModuleLayerManager.Layer.values()) {
            manager.getLayer(which).ifPresent(layers::add);
        }
        return layers;
    }

    @Override
    public Object mixinTransformer() throws Throwable {
        return GatedTransformationHandler.installedTransformer();
    }

    @Override
    public boolean mixinUntargeted(String className) {
        return GatedTransformationHandler.knownUntargeted(className);
    }

    @Override
    public boolean mixinLeavesFrameReads() {
        return GatedTransformationHandler.leavesFrameReads();
    }

    @Override
    public boolean mixinHeldByCurrentThread() {
        return GatedTransformationHandler.heldByCurrentThread();
    }

    @Override
    public void mixinLoaded(Type type, String reason) {
        GatedTransformationHandler.loadedElsewhere(type, reason);
    }

    @Override
    public boolean readsMixinsAhead() {
        return true;
    }

    @Override
    public void beforeLibraryPatches() {
        // Must precede ModLauncher creating the services.
        ServiceModPatches.apply();
    }

    @Override
    public void earlyStart() {
        EarlyCache.start(task -> {
            Thread t = new Thread(task, "argentum-class-cache-open");
            t.setDaemon(true);
            t.start();
        });
        EarlyJars.start();
    }

    @Override
    public Class<?> loaderClass() {
        return FMLLoader.class;
    }

    @Override
    public String versions() {
        return FMLLoader.versionInfo().neoForgeVersion() + ' ' + FMLLoader.versionInfo().mcVersion();
    }

    @Override
    public long accessTransformers(String internalName) {
        return AccessTransformerIndex.fingerprint(internalName);
    }

    @Override
    public void serviceLoading() {}

    @Override
    public void serviceLoaded() {
        EarlyWindowRepair.watch(ImmediateWindowHandler.class, ImmediateWindowProvider.class,
                () -> FMLLoader.versionInfo() == null ? null : new String[] {FMLLoader.versionInfo().mcVersion(), FMLLoader.versionInfo().neoForgeVersion()});
    }

    @Override
    public void initialized(LaunchConfig config, IEnvironment environment) {
        AccessTransformerIndex.install();
    }

    @Override
    public void scanned() {
        PreparedToml.clear();
        GameLayerBuilder.install();
    }

    @Override
    public void beforeDiscovery(IModFileCandidateLocator self, ILaunchContext context, IDiscoveryPipeline pipeline) {
        ParallelModsFolderLocator.install(self, pipeline);
    }

    @Override
    public List<Path> outerJars() {
        try {
            return List.copyOf(ModDirTransformerDiscoverer.allExcluded());
        } catch (Throwable t) {
            LOG.debug("Could not list service layer jars", t);
            return List.of();
        }
    }

    @Override
    public void offerMod(Path outer, String entry, IModFileCandidateLocator self, IDiscoveryPipeline pipeline) throws Exception {
        URI nestedUri = JarContents.of(outer).findFile(entry).orElseThrow(() -> new IllegalStateException("nested mod entry vanished"));
        Path nested = Path.of(nestedUri);
        URI layered = new URI("jij:" + nested.toAbsolutePath().toUri().getRawSchemeSpecificPart()).normalize();
        FileSystem nestedFs = FileSystems.newFileSystem(layered, Map.of("packagePath", nested));
        JarContents contents = JarContents.of(nestedFs.getPath("/"));
        var result = pipeline.addJarContent(contents, ModFileDiscoveryAttributes.DEFAULT.withLocator(self), IncompatibleFileReporting.ERROR);
        LOG.info("Offered nested Argentum mod {} from {}: {}", entry, outer.getFileName(), result.isPresent() ? "accepted" : "rejected");
    }

    @Override
    public void scanDependencies(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        MinecraftScanCache.scanMods(loadedMods, pipeline);
    }

    @Override
    public IModFile readModFile(IModFileReader self, Object jarContents, ModFileDiscoveryAttributes attributes) {
        return CachedModFileReader.read(self, (JarContents) jarContents, attributes);
    }

    @Override
    public void orderDependents() {
        ModOrder.orderDependents();
    }

    @Override
    public Stream<Path> indexedPackFind(Path start) {
        return ModPackIndex.enabled() ? ModPackIndex.find(start) : null;
    }

    @Override
    public String[] packIndex(Path packRoot) {
        return ModPackIndex.enabled() ? ModPackIndex.names(packRoot) : null;
    }

    @Override
    public boolean packFileAbsent(Path packRoot, String relative) {
        return ModPackIndex.enabled() && ModPackIndex.absentUnderRoot(packRoot, relative);
    }

    @Override
    public boolean packPathAbsent(Path path) {
        return ModPackIndex.enabled() && ModPackIndex.definitelyAbsent(path);
    }

    @Override
    public void verifyPackFind(Path start, List<Path> indexed, List<Path> walked) {
        ModPackIndex.verify(start, indexed, walked);
    }
}
