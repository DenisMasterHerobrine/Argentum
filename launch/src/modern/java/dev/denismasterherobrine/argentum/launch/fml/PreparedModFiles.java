package dev.denismasterherobrine.argentum.launch.fml;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

final class PreparedModFiles {
    private static final Map<JarContents, CachedFmlModFile> READY = Collections.synchronizedMap(new IdentityHashMap<>());

    private PreparedModFiles() {}

    static void put(JarContents contents, CachedFmlModFile mod) {
        READY.put(contents, mod);
    }

    static IModFile take(JarContents contents, ModFileDiscoveryAttributes attributes, IModFileReader reader) {
        CachedFmlModFile mod = READY.remove(contents);
        if (mod != null) {
            mod.setDiscoveryAttributes(attributes.withReader(reader));
        }
        return mod;
    }

    static void clear() {
        READY.clear();
    }
}
