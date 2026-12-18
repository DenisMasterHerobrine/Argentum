package dev.denismasterherobrine.argentum.launch.scan;

import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.io.ZipFsTuner;
import dev.denismasterherobrine.argentum.launch.patch.AccessTransformerIndex;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModJarMetadata;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.jetbrains.annotations.Nullable;

public final class ArgentumModFileReader implements IModFileReader {
    @Override
    public @Nullable IModFile read(JarContents jar, ModFileDiscoveryAttributes attributes) {
        LaunchConfig config = LaunchConfig.get();
        var fileSystem = dev.denismasterherobrine.argentum.launch.discovery.LockFreeJarContents.fileSystemOf(jar);
        if (fileSystem != null) {
            ZipFsTuner.tune(fileSystem);
        } else {
            ZipFsTuner.tuneAll();
        }
        if (config.disabled || (!config.fastScan && !config.scanCache)) {
            return null;
        }
        Path primary = jar.getPrimaryPath();
        if (primary == null) {
            return null;
        }
        boolean onDisk = primary.getFileSystem() == FileSystems.getDefault();
        ScanCache.Key nestedKey = null;
        if (onDisk) {
            if (!Files.isRegularFile(primary)) {
                return null;
            }
        } else {
            nestedKey = config.scanCache ? NestedJars.key(primary, attributes) : null;
            if (nestedKey == null) {
                return null;
            }
        }
        String typeString = jar.getManifest().getMainAttributes().getValue(ModFile.TYPE);
        IModFile.Type type;
        try {
            type = typeString != null ? IModFile.Type.valueOf(typeString) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
        ModFileDiscoveryAttributes attrs = attributes.withReader(this);
        CachedModFile mod;
        if (jar.findFile(JarModsDotTomlModFileReader.MODS_TOML).isPresent()) {
            ModJarMetadata metadata = new ModJarMetadata(jar);
            mod = new CachedModFile(SecureJar.from(jar, metadata), PreparedToml::parse, attrs);
            metadata.setModFile(mod);
        } else if (type != null) {
            mod = new CachedModFile(SecureJar.from(jar), JarModsDotTomlModFileReader::manifestParser, type, attrs);
        } else {
            return null;
        }
        if (!onDisk) {
            mod.useCacheKey(nestedKey, false);
        }
        if (config.feature("parallel_mod_discovery")) {
            precomputeDescriptor(mod.getSecureJar());
        }
        if (config.feature("parallel_mod_metadata") && mod.getModFileInfo() != null) {
            AccessTransformerIndex.parseAhead(mod);
        }
        return mod;
    }

    private static volatile java.util.concurrent.ThreadPoolExecutor descriptorPool;

    private static void precomputeDescriptor(SecureJar jar) {
        java.util.concurrent.ThreadPoolExecutor pool = descriptorPool;
        if (pool == null) {
            synchronized (ArgentumModFileReader.class) {
                pool = descriptorPool;
                if (pool == null) {
                    int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
                    java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
                    pool = new java.util.concurrent.ThreadPoolExecutor(threads, threads, 5, java.util.concurrent.TimeUnit.SECONDS,
                            new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                                Thread t = new Thread(r, "argentum-module-descriptor-" + n.getAndIncrement());
                                t.setDaemon(true);
                                return t;
                            });
                    pool.allowCoreThreadTimeOut(true);
                    descriptorPool = pool;
                }
            }
        }
        pool.execute(() -> {
            try {
                jar.moduleDataProvider().descriptor();
            } catch (Throwable ignored) {
                // FML computes it again when it needs it, and reports the problem then
            }
        });
    }

    @Override
    public int getPriority() {
        return HIGHEST_SYSTEM_PRIORITY;
    }

    @Override
    public String toString() {
        return "argentum cached mod file reader";
    }
}
