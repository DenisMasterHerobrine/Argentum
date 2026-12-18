package dev.denismasterherobrine.argentum.launch.scan;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class NestedJars {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");
    private static final String PATH_FILE_SYSTEM = "net.neoforged.jarjar.nio.pathfs.PathFileSystem";
    private static volatile MethodHandle getTarget;
    private static volatile boolean unavailable;

    private NestedJars() {}

    static ScanCache.Key key(Path primary, ModFileDiscoveryAttributes attributes) {
        IModFile parent = attributes.parent();
        if (parent == null) {
            return null;
        }
        ScanCache.Key parentKey = parent instanceof CachedModFile cached ? cached.cacheKey() : ScanCache.keyFor(parent.getFilePath());
        return ScanCache.nestedKey(parentKey, entry(primary.getFileSystem()));
    }

    private static String entry(FileSystem fs) {
        if (unavailable || !fs.getClass().getName().equals(PATH_FILE_SYSTEM)) {
            return null;
        }
        try {
            MethodHandle handle = getTarget;
            if (handle == null) {
                handle = getTarget = Internals.lookup().findVirtual(fs.getClass(), "getTarget", MethodType.methodType(Path.class));
            }
            Object target = handle.invoke(fs);
            String entry = target == null ? null : target.toString().replace('\\', '/');
            return entry != null && entry.endsWith(".jar") ? entry : null;
        } catch (Throwable t) {
            unavailable = true;
            LOG.debug("Jar-in-jar file systems do not match expectations; nested mods are scanned without the cache", t);
            return null;
        }
    }
}
