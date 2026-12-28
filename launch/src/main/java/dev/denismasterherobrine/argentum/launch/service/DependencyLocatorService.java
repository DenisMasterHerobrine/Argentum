package dev.denismasterherobrine.argentum.launch.service;

import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import java.util.List;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;

// Loaded by both generations of FML: must not name a class only one of them has.
public final class DependencyLocatorService implements IDependencyLocator {
    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        if (backend != null) {
            backend.scanDependencies(loadedMods, pipeline);
        }
    }

    @Override
    public String toString() {
        return "argentum game scan cache";
    }
}
