package dev.denismasterherobrine.argentum.launch.discovery;

import cpw.mods.jarhandling.JarContents;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.ModDirTransformerDiscoverer;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ArgentumModLocator implements IModFileCandidateLocator {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/locator");
    public static final String NESTED_MOD = "META-INF/argentum/argentum-mod.jar";

    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        ParallelModsFolderLocator.install(pipeline);
        for (Path jar : candidateOuterJars()) {
            if (!containsNestedMod(jar)) {
                continue;
            }
            try {
                JarContents outer = JarContents.of(jar);
                URI nestedUri = outer.findFile(NESTED_MOD).orElseThrow(() -> new IllegalStateException("nested mod entry vanished"));
                Path nested = Path.of(nestedUri);
                URI layered = new URI("jij:" + nested.toAbsolutePath().toUri().getRawSchemeSpecificPart()).normalize();
                FileSystem nestedFs = FileSystems.newFileSystem(layered, Map.of("packagePath", nested));
                JarContents contents = JarContents.of(nestedFs.getPath("/"));
                var attributes = ModFileDiscoveryAttributes.DEFAULT.withLocator(this);
                var result = pipeline.addJarContent(contents, attributes, IncompatibleFileReporting.ERROR);
                LOG.info("Offered nested Argentum mod from {}: {}", jar.getFileName(), result.isPresent() ? "accepted" : "rejected");
            } catch (Exception e) {
                LOG.error("Failed to offer the nested Argentum mod from {}", jar, e);
                pipeline.addIssue(ModLoadingIssue.error("fml.modloadingissue.brokenfile").withAffectedPath(jar).withCause(e));
            }
        }
    }

    private static List<Path> candidateOuterJars() {
        List<Path> result = new ArrayList<>();
        try {
            result.addAll(ModDirTransformerDiscoverer.allExcluded());
        } catch (Throwable t) {
            LOG.debug("Could not list service layer jars", t);
        }
        return result;
    }

    private static boolean containsNestedMod(Path jar) {
        if (!Files.isRegularFile(jar)) {
            return false;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(NESTED_MOD) != null;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public int getPriority() {
        return DEFAULT_PRIORITY;
    }

    @Override
    public String toString() {
        return "argentum nested mod";
    }
}
