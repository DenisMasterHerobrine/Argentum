package dev.denismasterherobrine.argentum.launch.scan;

import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.nio.file.Path;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.neoforgespi.language.ModFileScanData;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import net.neoforged.neoforgespi.locating.ModFileInfoParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CachedModFile extends ModFile {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");

    private ScanCache.Key cacheKey;
    private boolean explicitKey;
    private boolean fastScannable = true;

    public CachedModFile(SecureJar jar, ModFileInfoParser parser, ModFileDiscoveryAttributes attributes) {
        super(jar, parser, attributes);
    }

    public CachedModFile(SecureJar jar, ModFileInfoParser parser, IModFile.Type type, ModFileDiscoveryAttributes attributes) {
        super(jar, parser, type, attributes);
    }

    public void useCacheKey(ScanCache.Key key, boolean fastScannable) {
        this.cacheKey = key;
        this.explicitKey = true;
        this.fastScannable = fastScannable;
    }

    public ScanCache.Key cacheKey() {
        if (!explicitKey) {
            cacheKey = ScanCache.keyFor(getFilePath());
            explicitKey = true;
        }
        return cacheKey;
    }

    @Override
    public ModFileScanData compileContent() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || getSecureJar().hasSecurityData()) {
            return super.compileContent();
        }
        Path jar = getFilePath();
        ScanCache.Key key = config.scanCache ? cacheKey() : null;
        if (key != null) {
            ModFileScanData cached = ScanCache.load(key);
            if (cached != null) {
                StartupTimeline.SCAN_CACHE_HITS.incrementAndGet();
                cached.addModFileInfo(getModFileInfo());
                setSecurityStatus(SecureJar.Status.UNVERIFIED);
                return cached;
            }
            StartupTimeline.SCAN_CACHE_MISSES.incrementAndGet();
        }
        ModFileScanData data;
        if (config.fastScan && fastScannable) {
            data = new ModFileScanData();
            data.addModFileInfo(getModFileInfo());
            try {
                FastScanner.scan(jar, data);
                setSecurityStatus(SecureJar.Status.UNVERIFIED);
            } catch (IOException e) {
                LOG.warn("Fast scan of {} failed, falling back to FML's scanner", jar, e);
                data = super.compileContent();
            }
        } else {
            data = super.compileContent();
        }
        if (key != null && data != null) {
            ScanCache.storeAsync(key, data);
        }
        return data;
    }
}
