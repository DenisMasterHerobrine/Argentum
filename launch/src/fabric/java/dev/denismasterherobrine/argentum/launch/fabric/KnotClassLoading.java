package dev.denismasterherobrine.argentum.launch.fabric;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.cache.ClassPreloader;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.MixinPrefetch;
import dev.denismasterherobrine.argentum.launch.gate.MixinSession;
import dev.denismasterherobrine.argentum.launch.gate.MixinTargetIndex;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.patch.Hooks;
import dev.denismasterherobrine.argentum.launch.patch.MixinTransformerPatch;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Knot hands every class of the game and the mods to Mixin's transformer: that is where Argentum answers.
final class KnotClassLoading {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/classes");
    private static final String SERVICE = "net.fabricmc.loader.impl.launch.knot.MixinServiceKnot";
    private static final String OWN = "dev.denismasterherobrine.argentum.launch.";

    private static final ClassLoader LIBRARIES = FabricLauncherBase.class.getClassLoader();
    private static final AtomicLong SEEN = new AtomicLong();
    private static boolean serviceHooked;
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static volatile boolean begun;
    private static volatile Object transformer;
    private static volatile MixinTargetIndex index;
    private static volatile KnotClassCache cache;
    private static volatile MixinPrefetch prefetch;
    private static volatile boolean recording;
    private static boolean verify;

    private KnotClassLoading() {}

    static void install(LaunchConfig config) {
        if (!MixinTransformerPatch.applied()) {
            return; // the gate is off, or this Mixin is not known
        }
        verify = config.verify;
        if (config.feature("prefetch_mixin_classes")) {
            try {
                serviceHooked = Hooks.define(FabricLauncherBase.class, SERVICE, KnotClassLoading::patchService, a -> classNode((Object[]) a), LOG, "class reads of Mixin");
            } catch (Throwable t) {
                LOG.info("Mixin reads its classes itself ({})", t.toString());
            }
        }
        if (!MixinTransformerPatch.bytes(KnotClassLoading::transform)) {
            return;
        }
        StartupTimeline.addSection(KnotClassLoading::report);
    }

    private static byte[] patchService(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode m = Hooks.method(node, "getClassNode", "(Ljava/lang/String;ZI)Lorg/objectweb/asm/tree/ClassNode;");
        if (m == null) {
            return null;
        }
        Hooks.askFirst(node, m);
        return Hooks.write(node);
    }

    static Object transformer() {
        return transformer;
    }

    static boolean untargeted(String className) {
        MixinTargetIndex known = index;
        return known != null && Boolean.FALSE.equals(known.ownClaims(className));
    }

    // {service, class name, with transformers, reader flags}
    private static Object classNode(Object[] args) {
        MixinPrefetch p = prefetch;
        return p == null || !(boolean) args[2] ? null : p.take((String) args[1], (int) args[3]);
    }

    // With the first class the game's class loader hands over: from then on Mixin may be asked for classes.
    private static void begin(Object stock) {
        transformer = stock;
        try {
            LaunchConfig config = LaunchConfig.get();
            MixinTargetIndex targets = new MixinTargetIndex();
            MixinTransformerPatch.claims(targets::ownClaims);
            if (config.feature("class_cache")) {
                ScanIndexer.startOnce();
                if (config.feature("class_cache_mixin")) {
                    MixinSession.pin(stock, stock);
                }
                cache = KnotClassCache.open(config);
            }
            if (serviceHooked) {
                prefetch = MixinPrefetch.start(KnotClassLoading::beforeMixin, verify);
            }
            index = targets;
            if (ClassPreloader.enabled()) {
                ScanIndexer.startOnce();
                recording = true;
                ClassPreloader.start(FabricLauncherBase.getLauncher().getTargetClassLoader());
            }
        } catch (Throwable t) {
            LOG.warn("Part of Argentum's class loading stays off", t);
        } finally {
            begun = true;
        }
    }

    private static byte[] beforeMixin(String name) throws ClassNotFoundException {
        try {
            return FabricLauncherBase.getLauncher().getClassByteArray(name, true);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    // Null: Mixin's own way.
    private static byte[] transform(Object stock, String name, byte[] input, MixinTransformerPatch.Original original) {
        if (input == null) {
            return notFound(name);
        }
        // Argentum's own classes can be what this method is waiting for; no mixin targets them.
        if (name.startsWith(OWN)) {
            return input;
        }
        if (!begun) {
            // Never wait here: this thread holds the lock of the class it loads. That also covers a class begin() itself needs.
            if (!STARTED.compareAndSet(false, true)) {
                return null;
            }
            begin(stock);
        }
        SEEN.incrementAndGet();
        if (recording) {
            ClassPreloader.record(name);
        }
        byte[] out = transformed(name, input, original);
        MixinPrefetch p = prefetch;
        if (p != null && p.prepared()) {
            prefetch = null;
            p.finish();
        }
        return out;
    }

    // Knot also asks Mixin for the classes of the libraries below it, in case it has generated one of that name. Asking takes Mixin's lock while the
    // lock of the class is held: with another thread inside Mixin that needs the class, both would wait forever.
    private static byte[] notFound(String name) {
        if (LIBRARIES.getResource(name.replace('.', '/') + ".class") != null) {
            return MixinTransformerPatch.NO_CLASS;
        }
        ClassPreloader.decline();
        return null;
    }

    private static byte[] transformed(String name, byte[] input, MixinTransformerPatch.Original original) {
        MixinTargetIndex known = index;
        Boolean claims = known == null ? null : known.ownClaims(name);
        if (Boolean.FALSE.equals(claims)) {
            StartupTimeline.MIXIN_SKIPPED.incrementAndGet();
            return verify ? checked(name, input, original) : input;
        }
        StartupTimeline.MIXIN_DELEGATED.incrementAndGet();
        KnotClassCache c = cache;
        byte[] out = c == null || claims == null ? null : c.transform(name, input, original);
        if (out == null) {
            // Not known, or not kept: a preloading thread must not enter Mixin.
            ClassPreloader.decline();
            out = original.transform(input);
        }
        return out;
    }

    private static byte[] checked(String name, byte[] input, MixinTransformerPatch.Original original) {
        ClassPreloader.decline();
        byte[] plain = MixinTargetIndex.withoutIndex(() -> original.transform(input));
        if (!Arrays.equals(plain, input)) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: Mixin changes {}, which the target index does not know", name);
        }
        return plain;
    }

    private static String report() {
        StringBuilder sb = new StringBuilder("Class loading\n");
        StartupTimeline.row(sb, "classes handed to Mixin's transformer", SEEN.get());
        StartupTimeline.row(sb, "mixin: skipped (no targeting mixin)", StartupTimeline.MIXIN_SKIPPED.get());
        StartupTimeline.row(sb, "mixin: asked", StartupTimeline.MIXIN_DELEGATED.get());
        return sb.toString();
    }
}
