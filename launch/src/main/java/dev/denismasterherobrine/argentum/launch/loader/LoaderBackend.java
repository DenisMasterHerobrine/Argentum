package dev.denismasterherobrine.argentum.launch.loader;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Loaded on every loader: must not name a class of any of them.
public abstract class LoaderBackend {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static final String PACKAGE = "dev.denismasterherobrine.argentum.launch.";
    // The first one present decides. By name: each implementation links against classes only its own loader has.
    private static final String[][] LOADERS = {
            {"net.neoforged.fml.jarcontents.JarContents", PACKAGE + "fml.FmlBackend"},
            {"net.neoforged.fml.loading.FMLLoader", PACKAGE + "loader.ModLauncherBackend"},
            {"net.minecraftforge.fml.loading.FMLLoader", PACKAGE + "forge.ForgeBackend"},
            {"net.fabricmc.loader.impl.launch.knot.Knot", PACKAGE + "fabric.KnotBackend"}};
    private static final LoaderBackend INSTANCE = create();

    public record LoadedMod(String id, String version) {}

    public static LoaderBackend get() {
        return INSTANCE;
    }

    private static LoaderBackend create() {
        for (String[] loader : LOADERS) {
            if (present(loader[0])) {
                try {
                    return (LoaderBackend) Class.forName(loader[1]).getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException | LinkageError e) {
                    LOG.error("Argentum's part for this mod loader could not be started; nothing is optimized", e);
                    return new Unknown();
                }
            }
        }
        LOG.error("Argentum does not know this mod loader; nothing is optimized");
        return new Unknown();
    }

    private static boolean present(String className) {
        try {
            Class.forName(className, false, LoaderBackend.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    public abstract String name();

    // Of the folders and lists in the jar that are for this loader.
    public String versionSuffix() {
        return "";
    }

    public abstract Path gameDir();

    public abstract Path configDir();

    public abstract Path modsDir();

    public abstract boolean dedicatedServer();

    // Empty while the loader does not have them.
    public abstract List<LoadedMod> mods();

    public final String modVersion(String id) {
        for (LoadedMod mod : mods()) {
            if (mod.id().equals(id)) {
                return mod.version();
            }
        }
        return null;
    }

    // Null when the loader does not know it yet.
    public String earlyMinecraftVersion() {
        return null;
    }

    // Fills ClassIndex and ClassHierarchy on a thread of its own. What was indexed, for the timeline; null if that failed.
    public String indexClasses() throws Exception {
        return null;
    }

    // Whether a class (with dots) is one the game's class loader leaves to a loader below it.
    public Predicate<String> belowGame(ClassLoader gameLoader) throws Throwable {
        throw new IllegalStateException("not known for " + gameLoader.getClass().getName());
    }

    // The game's and the ones below it; empty until the game's exists.
    public List<ModuleLayer> layers() {
        return List.of();
    }

    // The transformer the loader hands classes to: mods may have wrapped Mixin's.
    public Object mixinTransformer() throws Throwable {
        return null;
    }

    // Answers without entering Mixin; false if not known.
    public boolean mixinUntargeted(String className) {
        return false;
    }

    public boolean mixinLeavesFrameReads() {
        return false;
    }

    public boolean mixinHeldByCurrentThread() {
        return false;
    }

    // The class is left to the thread that needs it; what does not involve other code can be done before.
    public void leftToOthers(String className) {}

    // A class came from the cache instead: what Mixin would have noted.
    public void mixinLoaded(Type type, String reason) {}

    public boolean readsMixinsAhead() {
        return false;
    }

    // Whether the loader hands Mixin's transformer bytes instead of a parsed class.
    public boolean mixinGetsBytes() {
        return false;
    }

    public void beforeLibraryPatches() {}

    // With the patches of Mixin: before the first use of what they change.
    public void patchOwnLibraries() {}

    public void earlyStart() {}

    public void orderDependents() {}

    public Stream<Path> indexedPackFind(Path start) {
        return null;
    }

    public String[] packIndex(Path packRoot) {
        return null;
    }

    public boolean packFileAbsent(Path packRoot, String relative) {
        return false;
    }

    public boolean packPathAbsent(Path path) {
        return false;
    }

    public void verifyPackFind(Path start, List<Path> indexed, List<Path> walked) {}

    public void afterStartup() {}

    private static final class Unknown extends LoaderBackend {
        @Override
        public String name() {
            return "unknown";
        }

        @Override
        public Path gameDir() {
            return Path.of("").toAbsolutePath();
        }

        @Override
        public Path configDir() {
            return null;
        }

        @Override
        public Path modsDir() {
            return gameDir().resolve("mods");
        }

        @Override
        public boolean dedicatedServer() {
            return false;
        }

        @Override
        public List<LoadedMod> mods() {
            return List.of();
        }
    }
}
