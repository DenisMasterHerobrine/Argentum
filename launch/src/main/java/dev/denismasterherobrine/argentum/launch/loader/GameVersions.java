package dev.denismasterherobrine.argentum.launch.loader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GameVersions {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static final String ROOT = "META-INF/argentum/";
    private static final String LOADER = LoaderBackend.get().versionSuffix();
    private static final List<String> SUPPORTED = read();

    private GameVersions() {}

    public static String modEntry(String version) {
        return ROOT + version + LOADER + "/argentum-mod.jar";
    }

    // Empty in a development launch, where the mod is not nested in this jar.
    public static List<String> supported() {
        return SUPPORTED;
    }

    public static boolean isSupported(String version) {
        return version == null || SUPPORTED.isEmpty() || SUPPORTED.contains(version);
    }

    public static String fromArguments(String[] arguments) {
        for (int i = 0; arguments != null && i < arguments.length; i++) {
            if (arguments[i].equals("--fml.mcVersion") && i + 1 < arguments.length) {
                return arguments[i + 1];
            }
            if (arguments[i].startsWith("--fml.mcVersion=")) {
                return arguments[i].substring("--fml.mcVersion=".length());
            }
        }
        return null;
    }

    private static List<String> read() {
        try (InputStream in = GameVersions.class.getClassLoader().getResourceAsStream(ROOT + "versions" + LOADER + ".txt")) {
            if (in == null) {
                return List.of();
            }
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines()
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
        } catch (IOException e) {
            LOG.warn("Could not read the list of supported Minecraft versions", e);
            return List.of();
        }
    }
}
