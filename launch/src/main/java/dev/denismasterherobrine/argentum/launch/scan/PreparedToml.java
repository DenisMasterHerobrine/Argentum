package dev.denismasterherobrine.argentum.launch.scan;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.neoforged.fml.loading.LogMarkers;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;
import net.neoforged.fml.loading.moddiscovery.NightConfigWrapper;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PreparedToml {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");
    private static final Logger FML_LOG = LoggerFactory.getLogger(ModFileParser.class);
    private static final Map<FileSystem, CompletableFuture<UnmodifiableConfig>> PARSED = new ConcurrentHashMap<>();
    private static final AtomicInteger USED = new AtomicInteger();

    private PreparedToml() {}

    private static boolean enabled() {
        LaunchConfig config = LaunchConfig.get();
        return !config.disabled && config.feature("parallel_mod_metadata");
    }

    public static void prepare(FileSystem jar) {
        if (!enabled()) {
            return;
        }
        CompletableFuture<UnmodifiableConfig> future = new CompletableFuture<>();
        if (PARSED.putIfAbsent(jar, future) != null) {
            return;
        }
        UnmodifiableConfig config = null;
        try {
            Path toml = jar.getPath(JarModsDotTomlModFileReader.MODS_TOML);
            if (Files.exists(toml)) {
                config = read(toml);
            }
        } catch (Throwable t) {
            // FML parses it itself and reports the problem
        } finally {
            future.complete(config);
        }
    }

    private static UnmodifiableConfig read(Path toml) {
        FileConfig fileConfig = FileConfig.builder(toml).build();
        fileConfig.load();
        fileConfig.close();
        TomlFormat format = TomlFormat.instance();
        return format.createParser().parse(format.createWriter().writeToString(fileConfig)).unmodifiable();
    }

    public static IModFileInfo parse(IModFile file) {
        if (!enabled()) {
            return ModFileParser.modsTomlParser(file);
        }
        ModFile modFile = (ModFile) file;
        Path toml = modFile.findResource(JarModsDotTomlModFileReader.MODS_TOML);
        CompletableFuture<UnmodifiableConfig> prepared = PARSED.get(toml.getFileSystem());
        if (prepared == null) {
            prepare(toml.getFileSystem());
            prepared = PARSED.get(toml.getFileSystem());
        }
        UnmodifiableConfig config = prepared == null ? null : prepared.join();
        if (config == null) {
            return ModFileParser.modsTomlParser(file);
        }
        if (LaunchConfig.get().verify && !config.valueMap().toString().equals(read(toml).valueMap().toString())) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: the mods.toml of {} was read differently ahead of time", modFile.getFilePath());
        }
        USED.incrementAndGet();
        FML_LOG.debug(LogMarkers.LOADING, "Considering mod file candidate {}", modFile.getFilePath());
        NightConfigWrapper wrapper = new NightConfigWrapper(config);
        return new ModFileInfo(modFile, wrapper, wrapper::setFile);
    }

    public static void clear() {
        if (!PARSED.isEmpty()) {
            PARSED.clear();
            StartupTimeline.mark("discovery.mods_toml (" + USED.get() + " uses of files parsed ahead)");
        }
    }
}
