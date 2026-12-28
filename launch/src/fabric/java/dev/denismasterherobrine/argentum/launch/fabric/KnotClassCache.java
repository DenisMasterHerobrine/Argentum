package dev.denismasterherobrine.argentum.launch.fabric;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ClassBytes;
import dev.denismasterherobrine.argentum.launch.cache.ClassCache;
import dev.denismasterherobrine.argentum.launch.cache.ClassCacheStore;
import dev.denismasterherobrine.argentum.launch.cache.ClassPreloader;
import dev.denismasterherobrine.argentum.launch.cache.EarlyCache;
import dev.denismasterherobrine.argentum.launch.cache.Fingerprints;
import dev.denismasterherobrine.argentum.launch.cache.MixinCacheSupport;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.patch.MixinTransformerPatch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.MixinEnvironment;

// The class cache on Fabric. Access wideners and the loader's own patches are in the bytes already: only Mixin decides what comes out.
final class KnotClassCache extends ClassCache {
    private static final long KEY = 0x6A09E667F3BCC909L;

    private KnotClassCache(ClassCacheStore store, long loadNanos, MixinCacheSupport mixin, boolean verify) {
        super(store, loadNanos, mixin, verify);
    }

    static KnotClassCache open(LaunchConfig config) {
        long start = System.nanoTime();
        try {
            Path dir = LoaderBackend.get().gameDir().resolve(".argentum").resolve("classes");
            ClassCacheStore store = ClassCacheStore.open(dir, environment(), EarlyCache.takeStore());
            KnotClassCache cache = new KnotClassCache(store, System.nanoTime() - start, mixinSupport(config), config.verify);
            cache.started(start);
            return cache;
        } catch (Throwable t) {
            LOG.warn("Class cache unavailable (the loader's internals differ); classes are transformed as usual", t);
            return null;
        }
    }

    private static long environment() throws IOException {
        long h = ClassBytes.mixStrong(0x0123456789ABCDEFL, "knot-format-" + FORMAT);
        h = ClassBytes.mixStrong(h, System.getProperty("java.vm.version"));
        for (Class<?> code : List.of(ClassCache.class, FabricLauncherBase.class, MixinEnvironment.class, ClassReader.class)) {
            h = ClassBytes.mix(h, Fingerprints.codeSource(code));
        }
        LoaderBackend loader = LoaderBackend.get();
        h = ClassBytes.mixStrong(h, loader.dedicatedServer() ? "server" : "client");
        h = ClassBytes.mixStrong(h, String.valueOf(loader.earlyMinecraftVersion()));
        // Their classes are not in the index: a changed hierarchy in one would go unnoticed.
        TreeSet<String> libraries = new TreeSet<>();
        for (Path library : FabricLauncherBase.getLauncher().getClassPath()) {
            libraries.add(library.getFileName() + " " + (Files.isRegularFile(library) ? Files.size(library) : 0));
        }
        for (String library : libraries) {
            h = ClassBytes.mixStrong(h, library);
        }
        return mixinProperties(h);
    }

    // Null: Mixin's own way.
    byte[] transform(String name, byte[] input, MixinTransformerPatch.Original original) {
        return transform(name, input, original, false);
    }

    // ahead: see Plan.
    private byte[] transform(String name, byte[] input, MixinTransformerPatch.Original original, boolean ahead) {
        if (!active || input.length == 0) {
            return null;
        }
        Type type = Type.getObjectType(name.replace('.', '/'));
        Plan plan = new Plan();
        plan.mixinClaims = true;
        try {
            plan = withMixins(plan, type.getInternalName(), name, KEY);
            plan.ahead = ahead;
        } catch (ClassPreloader.Declined e) {
            throw e;
        } catch (Throwable t) {
            disable(t);
            return null;
        }
        return cached(input, name, ClassCacheStore.REASONS[0], 0, type, plan, () -> original.transform(input), () -> transform(name, input, original, true));
    }
}
