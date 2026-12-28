package dev.denismasterherobrine.argentum.launch.forge;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import dev.denismasterherobrine.argentum.launch.EarlyStart;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.gate.GatedTransformationHandler;
import dev.denismasterherobrine.argentum.launch.layer.GameLayerBuilder;
import dev.denismasterherobrine.argentum.launch.loader.GameVersions;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.loader.ModuleLoaders;
import dev.denismasterherobrine.argentum.launch.loader.OnModLauncher;
import dev.denismasterherobrine.argentum.launch.patch.EarlyWindowRepair;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.ImmediateWindowHandler;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import net.minecraftforge.fml.loading.LoadingModList;
import org.objectweb.asm.Type;

// Forge for Minecraft 1.20.1: FML 47 on ModLauncher 10.
public final class ForgeBackend extends LoaderBackend implements OnModLauncher {
    @Override
    public String name() {
        return "Forge";
    }

    @Override
    public String versionSuffix() {
        return "-forge";
    }

    @Override
    public Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public Path modsDir() {
        return FMLPaths.MODSDIR.get();
    }

    @Override
    public boolean dedicatedServer() {
        return FMLLoader.getDist().isDedicatedServer();
    }

    @Override
    public List<LoadedMod> mods() {
        LoadingModList list = FMLLoader.getLoadingModList();
        return list == null ? List.of() : list.getMods().stream().map(mod -> new LoadedMod(mod.getModId(), mod.getVersion().toString())).toList();
    }

    // FML reads its arguments after it has loaded the services.
    @Override
    public String earlyMinecraftVersion() {
        String command = System.getProperty("sun.java.command");
        return command == null ? null : GameVersions.fromArguments(command.split("\\s+"));
    }

    @Override
    public String indexClasses() throws Exception {
        return ForgeScans.index();
    }

    @Override
    public Predicate<String> belowGame(ClassLoader gameLoader) throws Throwable {
        return ModuleLoaders.belowGame(gameLoader);
    }

    @Override
    public List<ModuleLayer> layers() {
        IModuleLayerManager manager = Launcher.INSTANCE.findLayerManager().orElse(null);
        List<ModuleLayer> layers = new ArrayList<>();
        if (manager != null) {
            for (IModuleLayerManager.Layer which : IModuleLayerManager.Layer.values()) {
                manager.getLayer(which).ifPresent(layers::add);
            }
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
    public void earlyStart() {
        EarlyCache.start(task -> {
            Thread t = new Thread(task, "argentum-class-cache-open");
            t.setDaemon(true);
            t.start();
        });
    }

    @Override
    public Class<?> loaderClass() {
        return FMLLoader.class;
    }

    @Override
    public String versions() {
        return FMLLoader.versionInfo().forgeVersion() + ' ' + FMLLoader.versionInfo().mcVersion();
    }

    @Override
    public long accessTransformers(String internalName) {
        return AccessTransformers.fingerprint(internalName);
    }

    @Override
    public void serviceLoading() {
        // Forge has nothing earlier to hook into.
        EarlyStart.begin(null);
    }

    @Override
    public void serviceLoaded() {
        EarlyWindowRepair.watch(ImmediateWindowHandler.class, ImmediateWindowProvider.class,
                () -> FMLLoader.versionInfo() == null ? null : new String[] {FMLLoader.versionInfo().mcVersion(), FMLLoader.versionInfo().forgeVersion()});
    }

    @Override
    public void initialized(LaunchConfig config, IEnvironment environment) {
        ForgePluginGate.install(config);
    }

    @Override
    public void scanned() {
        GameLayerBuilder.install();
    }
}
