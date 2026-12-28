package dev.denismasterherobrine.argentum.launch.fabric;

import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

public final class KnotBackend extends LoaderBackend {
    private final FabricLoader loader = FabricLoader.getInstance();

    @Override
    public String name() {
        return "Fabric";
    }

    @Override
    public String versionSuffix() {
        return "-fabric";
    }

    @Override
    public Path gameDir() {
        return loader.getGameDir();
    }

    @Override
    public Path configDir() {
        return loader.getConfigDir();
    }

    @Override
    public Path modsDir() {
        String chosen = System.getProperty("fabric.modsFolder");
        return chosen != null ? Path.of(chosen) : gameDir().resolve("mods");
    }

    @Override
    public boolean dedicatedServer() {
        return loader.getEnvironmentType() == EnvType.SERVER;
    }

    @Override
    public List<LoadedMod> mods() {
        return loader.getAllMods().stream().map(mod -> new LoadedMod(mod.getMetadata().getId(), mod.getMetadata().getVersion().getFriendlyString())).toList();
    }

    @Override
    public String earlyMinecraftVersion() {
        return loader.getModContainer("minecraft").map(game -> game.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }

    @Override
    public void earlyStart() {
        ScanIndexer.startOnce();
        EarlyCache.start(task -> {
            Thread t = new Thread(task, "argentum-class-cache-open");
            t.setDaemon(true);
            t.start();
        });
    }

    @Override
    public String indexClasses() throws Exception {
        return KnotScans.index();
    }

    // The game, the mods and their libraries are indexed; everything else is below or does not matter to the order.
    @Override
    public Predicate<String> belowGame(ClassLoader gameLoader) {
        return name -> ClassHierarchy.supertypes(name.replace('.', '/')) == null;
    }

    @Override
    public boolean mixinGetsBytes() {
        return true;
    }

    @Override
    public Object mixinTransformer() {
        return KnotClassLoading.transformer();
    }

    @Override
    public boolean mixinUntargeted(String className) {
        return KnotClassLoading.untargeted(className);
    }
}
