package dev.denismasterherobrine.argentum.launch.forge;

import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.loader.GameVersions;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.ModDirTransformerDiscoverer;
import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileModLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Offers Forge the mod that is nested in Argentum's own jar.
public final class ForgeModLocator extends AbstractJarFileModLocator {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/locator");

    @Override
    public List<ModFileOrException> scanMods() {
        String version = FMLLoader.versionInfo().mcVersion();
        if (!GameVersions.isSupported(version)) {
            LaunchConfig.refuse(version);
            return List.of();
        }
        if (GameVersions.supported().isEmpty()) {
            return List.of(); // a development launch
        }
        String entry = GameVersions.modEntry(version);
        List<ModFileOrException> found = new ArrayList<>();
        for (Path jar : ModDirTransformerDiscoverer.allExcluded().stream().distinct().toList()) {
            if (contains(jar, entry)) {
                try {
                    // The jij file system is keyed by the path in a union file system, which every jar of Forge's is.
                    Path nested = SecureJar.from(jar).getPath(entry);
                    URI layered = new URI("jij:" + nested.toAbsolutePath().toUri().getRawSchemeSpecificPart()).normalize();
                    FileSystem opened = FileSystems.newFileSystem(layered, Map.of("packagePath", nested));
                    found.add(createMod(opened.getPath("/")));
                    LOG.info("Offered nested Argentum mod {} from {}", entry, jar.getFileName());
                } catch (Exception e) {
                    LOG.error("Failed to offer the nested Argentum mod from {}", jar, e);
                }
            }
        }
        return found;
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

    @Override
    public Stream<Path> scanCandidates() {
        return Stream.empty();
    }

    @Override
    public String name() {
        return "argentum nested mod";
    }

    @Override
    public void initArguments(Map<String, ?> arguments) {}
}
