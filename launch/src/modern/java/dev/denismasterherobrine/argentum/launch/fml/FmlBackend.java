package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.EarlyStart;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.diag.UnwrittenLogLevels;
import dev.denismasterherobrine.argentum.launch.loader.NeoForgeBackend;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FmlBackend extends NeoForgeBackend {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");

    @Override
    public String name() {
        return "FML";
    }

    @Override
    public String minecraftVersion(ILaunchContext context) {
        String version = context.getVersions().mcVersion();
        return version != null ? version : fromGame();
    }

    @Override
    public String earlyMinecraftVersion() {
        FMLLoader loader = FMLLoader.getCurrentOrNull();
        String version = loader == null ? null : loader.getVersionInfo().mcVersion();
        return version != null ? version : fromGame();
    }

    private static String fromGame() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try (InputStream in = loader.getResourceAsStream("version.json")) {
            if (in == null) {
                return null;
            }
            var matcher = java.util.regex.Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public Dist dist() {
        return FMLLoader.getCurrent().getDist();
    }

    @Override
    public LoadingModList modList() {
        FMLLoader loader = FMLLoader.getCurrentOrNull();
        try {
            return loader == null ? null : loader.getLoadingModList();
        } catch (IllegalStateException e) {
            return null; // not discovered yet
        }
    }

    @Override
    public List<ModuleLayer> layers() {
        List<ModuleLayer> layers = new ArrayList<>();
        layers.add(FMLLoader.getCurrent().getGameLayer());
        for (int i = 0; i < layers.size(); i++) {
            for (ModuleLayer parent : layers.get(i).parents()) {
                if (!layers.contains(parent)) {
                    layers.add(parent);
                }
            }
        }
        return layers;
    }

    @Override
    public Object mixinTransformer() throws Throwable {
        return ClassLoading.mixinTransformer();
    }

    @Override
    public boolean mixinUntargeted(String className) {
        return ClassLoading.mixinUntargeted(className);
    }

    @Override
    public void leftToOthers(String className) {
        ClassLoading.readAhead(className);
    }

    @Override
    public void mixinLoaded(Type type, String reason) {
        ClassLoading.mixinLoaded(type);
    }

    // Before FML's mods folder locator, after the ones that find the game.
    @Override
    public int locatorPriority() {
        return 500;
    }

    @Override
    public void earlyStart() {
        EarlyOpener.start();
        EarlyCache.start(task -> {
            Thread t = new Thread(task, "argentum-class-cache-open");
            t.setDaemon(true);
            t.start();
        });
    }

    @Override
    public void beforeDiscovery(IModFileCandidateLocator self, ILaunchContext context, IDiscoveryPipeline pipeline) {
        LaunchConfig config = LaunchConfig.load();
        StartupTimeline.mark("argentum.discovery");
        LOG.info("Argentum {} launch component on FML's own class loading", version());
        if (config.timeline) {
            StartupTimeline.installShutdownHook();
        }
        EarlyStart.startIfMissed();
        // Must precede FML's first use of Mixin.
        EarlyStart.finish();
        if (config.disabled) {
            return;
        }
        plainClientConsole(config, context);
        UnwrittenLogLevels.install(config);
        FastModules.install(config);
        AccessTransformerPatch.install(config);
        ClassLoading.install(config);
        FastNestedJars.install(pipeline);
        ModsFolder.offer(context, pipeline);
    }

    private static void plainClientConsole(LaunchConfig config, ILaunchContext context) {
        if (config.feature("plain_client_console") && System.getProperty("terminal.jline") == null
                && context.getRequiredDistribution() == Dist.CLIENT) {
            System.setProperty("terminal.jline", "false");
        }
    }

    @Override
    public List<Path> outerJars() {
        try {
            return List.of(Path.of(FmlBackend.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException | NullPointerException e) {
            LOG.debug("Could not find Argentum's own jar", e);
            return List.of();
        }
    }

    @Override
    public void offerMod(Path outer, String entry, IModFileCandidateLocator self, IDiscoveryPipeline pipeline) throws Exception {
        Path nested = NestedModFile.extract(outer, entry);
        var result = pipeline.addJarContent(JarContents.ofPath(nested), ModFileDiscoveryAttributes.DEFAULT.withLocator(self), IncompatibleFileReporting.ERROR);
        LOG.info("Offered nested Argentum mod {} from {}: {}", entry, outer.getFileName(), result.isPresent() ? "accepted" : "rejected");
    }

    @Override
    public IModFile readModFile(IModFileReader self, Object jarContents, ModFileDiscoveryAttributes attributes) {
        return CachedFmlModFile.read(self, (JarContents) jarContents, attributes);
    }

    private static String version() {
        String v = FmlBackend.class.getPackage().getImplementationVersion();
        return v != null ? v : "dev";
    }
}
