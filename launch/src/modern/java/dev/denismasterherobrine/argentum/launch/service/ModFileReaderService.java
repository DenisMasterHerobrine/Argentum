package dev.denismasterherobrine.argentum.launch.service;

import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

// The two generations of FML have the same interface with a different JarContents: each one finds its own method here.
public final class ModFileReaderService implements IModFileReader {
    @Override
    public IModFile read(net.neoforged.fml.jarcontents.JarContents jar, ModFileDiscoveryAttributes attributes) {
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        return backend == null ? null : backend.readModFile(this, jar, attributes);
    }

    public IModFile read(cpw.mods.jarhandling.JarContents jar, ModFileDiscoveryAttributes attributes) {
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        return backend == null ? null : backend.readModFile(this, jar, attributes);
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
