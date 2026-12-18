package dev.denismasterherobrine.argentum.launch.scan;

import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileInfoParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MinecraftScanCacheLocator implements IDependencyLocator {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");
    private static final Set<String> GAME_MODS = Set.of("minecraft", "neoforge");
    private static final String UNION_FS = "cpw.mods.niofs.union.UnionFileSystem";

    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.scanCache) {
            return;
        }
        for (IModFile file : loadedMods) {
            String modId = gameModId(file);
            if (modId == null) {
                continue;
            }
            if (file.getClass() != ModFile.class) {
                LOG.debug("The {} mod file is a {}, left alone", modId, file.getClass().getName());
                continue;
            }
            try {
                replace((ModFile) file, modId, pipeline);
            } catch (Throwable t) {
                LOG.info("The {} class scan stays uncached (discovery internals do not match expectations): {}", modId, t.toString());
            }
        }
    }

    private static String gameModId(IModFile file) {
        if (file.getModFileInfo() == null || file.getModInfos().size() != 1) {
            return null;
        }
        String modId = file.getModInfos().getFirst().getModId();
        return GAME_MODS.contains(modId) ? modId : null;
    }

    private static void replace(ModFile original, String modId, IDiscoveryPipeline pipeline) throws Throwable {
        SecureJar jar = original.getSecureJar();
        if (jar.hasSecurityData()) {
            LOG.debug("The {} jar is signed, left alone", modId);
            return;
        }
        List<Path> paths = basePaths(jar);
        ScanCache.Key key = ScanCache.combinedKey(paths);
        if (key != null && isFiltered(jar)) {
            key = new ScanCache.Key(key.path() + "|filtered by FML " + FMLLoader.versionInfo().fmlVersion(), key.size(), key.mtime());
        }
        if (key == null) {
            LOG.debug("The {} mod file is not made of jar files ({}), left alone", modId, paths);
            return;
        }
        @SuppressWarnings("unchecked")
        List<ModFile> files = (List<ModFile>) Internals.getField(pipeline, pipeline.getClass(), "loadedFiles", List.class);
        int index = -1;
        for (int i = 0; i < files.size(); i++) {
            if (files.get(i) == original) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            LOG.debug("The {} mod file is not in the discovered file list, left alone", modId);
            return;
        }
        ModFileInfoParser parser = (ModFileInfoParser) Internals.getField(original, ModFile.class, "parser", ModFileInfoParser.class);
        CachedModFile cached = new CachedModFile(jar, parser, original.getType(), original.getDiscoveryAttributes());
        cached.useCacheKey(key, false);
        if (!modId.equals(gameModId(cached))) {
            return;
        }
        files.set(index, cached);
        LOG.info("The {} class scan is cached", modId);
    }

    private static List<Path> basePaths(SecureJar jar) throws Throwable {
        FileSystem fs = jar.getRootPath().getFileSystem();
        if (!fs.getClass().getName().equals(UNION_FS)) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (Object base : (List<?>) Internals.getField(fs, fs.getClass(), "basepaths", List.class)) {
            paths.add((Path) base);
        }
        return paths;
    }

    private static boolean isFiltered(SecureJar jar) throws Throwable {
        FileSystem fs = jar.getRootPath().getFileSystem();
        Class<?> filterType = Class.forName("cpw.mods.niofs.union.UnionPathFilter", false, fs.getClass().getClassLoader());
        return Internals.getField(fs, fs.getClass(), "pathFilter", filterType) != null;
    }

    @Override
    public String toString() {
        return "argentum game scan cache";
    }
}
