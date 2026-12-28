package dev.denismasterherobrine.argentum.launch.service;

import dev.denismasterherobrine.argentum.launch.EarlyStart;
import dev.denismasterherobrine.argentum.launch.discovery.NestedMod;
import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

// Loaded by both generations of FML: must not name a class only one of them has.
public final class ModLocatorService implements IModFileCandidateLocator {
    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        if (backend == null) {
            return;
        }
        String version = backend.minecraftVersion(context);
        EarlyStart.gameVersionKnown(version);
        backend.beforeDiscovery(this, context, pipeline);
        NestedMod.offer(this, version, pipeline);
    }

    @Override
    public int getPriority() {
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        return backend == null ? DEFAULT_PRIORITY : backend.locatorPriority();
    }

    @Override
    public String toString() {
        return "argentum nested mod";
    }
}
