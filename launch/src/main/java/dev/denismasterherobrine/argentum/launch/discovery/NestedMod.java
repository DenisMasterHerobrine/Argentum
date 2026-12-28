package dev.denismasterherobrine.argentum.launch.discovery;

import dev.denismasterherobrine.argentum.launch.loader.GameVersions;
import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NestedMod {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/locator");

    private NestedMod() {}

    public static void offer(IModFileCandidateLocator self, String version, IDiscoveryPipeline pipeline) {
        if (GameVersions.supported().isEmpty()) {
            LOG.debug("No nested mods in this jar (a development launch)");
            return;
        }
        if (version == null || !GameVersions.supported().contains(version)) {
            LOG.warn("This Argentum jar has no part for Minecraft {}: it does nothing here. It supports {}.",
                    version, String.join(", ", GameVersions.supported()));
            return;
        }
        String entry = GameVersions.modEntry(version);
        NeoForgeBackend backend = NeoForgeBackend.neoForge();
        for (Path jar : backend.outerJars()) {
            if (!contains(jar, entry)) {
                continue;
            }
            try {
                backend.offerMod(jar, entry, self, pipeline);
            } catch (Exception e) {
                LOG.error("Failed to offer the nested Argentum mod from {}", jar, e);
                pipeline.addIssue(ModLoadingIssue.error("fml.modloadingissue.brokenfile").withAffectedPath(jar).withCause(e));
            }
        }
    }

    private static boolean contains(Path jar, String entry) {
        if (!Files.isRegularFile(jar)) {
            return false;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(entry) != null;
        } catch (Exception e) {
            return false;
        }
    }
}
