package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.scan.ScanCache;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;
import net.neoforged.fml.loading.moddiscovery.ModJarMetadata;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.fml.loading.modscan.Scanner;
import net.neoforged.neoforgespi.language.ModFileScanData;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import net.neoforged.neoforgespi.locating.ModFileInfoParser;

public final class CachedFmlModFile extends ModFile {
    private CompletableFuture<ModFileScanData> scan;

    private CachedFmlModFile(JarContents contents, JarModuleInfo metadata, ModFileInfoParser parser, Type type, ModFileDiscoveryAttributes attributes) {
        super(contents, metadata, parser, type, attributes);
    }

    static IModFile read(IModFileReader self, JarContents jar, ModFileDiscoveryAttributes attributes) {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !(jar instanceof JarFileContents)) {
            return null;
        }
        IModFile prepared = PreparedModFiles.take(jar, attributes, self);
        return prepared != null ? prepared : config.scanCache ? create(self, jar, attributes) : null;
    }

    static CachedFmlModFile create(IModFileReader self, JarContents jar, ModFileDiscoveryAttributes attributes) {
        String typeString = jar.getManifest().getMainAttributes().getValue(TYPE);
        Type type;
        try {
            type = typeString == null ? null : Type.valueOf(typeString);
        } catch (IllegalArgumentException e) {
            return null; // FML's reader reports it
        }
        ModFileDiscoveryAttributes attrs = attributes.withReader(self);
        if (jar.containsFile(JarModsDotTomlModFileReader.MODS_TOML)) {
            ModJarMetadata metadata = new ModJarMetadata();
            CachedFmlModFile mod = new CachedFmlModFile(jar, metadata, ModFileParser::modsTomlParser, type == null ? Type.MOD : type, attrs);
            metadata.setModFile(mod);
            return mod;
        }
        return type == null ? null : new CachedFmlModFile(jar, null, JarModsDotTomlModFileReader::manifestParser, type, attrs);
    }

    @Override
    public synchronized CompletionStage<ModFileScanData> startScan(Executor executor) {
        if (scan != null) {
            throw new IllegalStateException("The mod file scan was already started.");
        }
        scan = CompletableFuture.supplyAsync(this::scanCached, executor);
        return scan;
    }

    private ModFileScanData scanCached() {
        LaunchConfig config = LaunchConfig.get();
        ScanCache.Key key = config.scanCache && !config.disabled ? key() : null;
        if (key != null) {
            ModFileScanData cached = ScanCache.load(key);
            if (cached != null) {
                StartupTimeline.SCAN_CACHE_HITS.incrementAndGet();
                cached.addModFileInfo(getModFileInfo());
                return cached;
            }
            StartupTimeline.SCAN_CACHE_MISSES.incrementAndGet();
        }
        ModFileScanData data = new Scanner(this).scan();
        if (key != null) {
            ScanCache.storeAsync(key, data);
        }
        return data;
    }

    private ScanCache.Key key() {
        List<Path> roots = List.copyOf(getContents().getContentRoots());
        return roots.size() == 1 ? ScanCache.keyFor(roots.getFirst()) : null;
    }

    @Override
    public ModFileScanData getScanResult() {
        CompletableFuture<ModFileScanData> running;
        synchronized (this) {
            running = scan;
        }
        if (running == null) {
            throw new IllegalStateException("Scanning of this mod file has not started yet.");
        }
        try {
            return running.get();
        } catch (ExecutionException e) {
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for mod file scan to complete.");
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (scan != null) {
                scan.cancel(true);
                scan = null;
            }
        }
        super.close();
    }
}
