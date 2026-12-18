package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.TransformStore;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ClassIndex;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LibJfSupertypes {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String CALLER = "io.gitlab.jfronny.libjf.unsafe.asm.patch.targeting.InterfaceImplTargetPatch";
    private static final Set<String> KNOWN_PLUGINS = Set.of("mixin", "slf4jfixer", "runtime_enum_extender", "accesstransformer", "runtimedistcleaner", "modernfix");
    private static final StackWalker WALKER = StackWalker.getInstance();

    private static final String REASON = "mixin";

    private static volatile Boolean enabled;
    private static TransformStore transformStore;
    private static MethodHandle needsTransforming;
    private static List<ILaunchPluginService> otherPlugins = List.of();

    private LibJfSupertypes() {}

    static ClassNode lookup(String name, boolean runTransformers, int readerFlags) {
        if (!runTransformers || readerFlags != ClassReader.EXPAND_FRAMES || !enabled()) {
            return null;
        }
        // Frame 0: here, 1: GatedMixinPlugin.getClassNode, 2: its caller.
        String caller = WALKER.walk(frames -> frames.skip(2).findFirst().map(StackWalker.StackFrame::getClassName).orElse(null));
        if (!CALLER.equals(caller)) {
            return null;
        }
        String internal = name.replace('.', '/');
        if (!Boolean.FALSE.equals(ClassIndex.needsDistCleaning(internal))) {
            return null;
        }
        String[] supers = ClassHierarchy.supertypes(internal);
        if (supers == null) {
            return null;
        }
        try {
            if ((boolean) needsTransforming.invoke(transformStore, internal)) {
                return null;
            }
            if (!otherPlugins.isEmpty()) {
                Type type = Type.getObjectType(internal);
                for (ILaunchPluginService plugin : otherPlugins) {
                    EnumSet<ILaunchPluginService.Phase> phases = plugin.handlesClass(type, false, REASON);
                    if (phases != null && !phases.isEmpty()) {
                        return null;
                    }
                }
            }
        } catch (Throwable t) {
            enabled = false;
            LOG.debug("Transformer lookup failed; LibJF supertype shortcut off", t);
            return null;
        }
        StartupTimeline.LIBJF_SUPERTYPES.incrementAndGet();
        ClassNode node = new ClassNode();
        node.name = internal;
        node.interfaces = new ArrayList<>(Arrays.asList(supers));
        return node;
    }

    static void verify(String name, ClassNode shortcut, ClassNode real) {
        Set<String> expected = new HashSet<>(real.interfaces);
        if (real.superName != null) {
            expected.add(real.superName);
        }
        if (!new HashSet<>(shortcut.interfaces).equals(expected) || !shortcut.name.equals(real.name)) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.warn("VERIFY MISMATCH: LibJF supertypes of {}: index {} vs class {}", name, shortcut.interfaces, expected);
        }
    }

    private static boolean enabled() {
        Boolean e = enabled;
        if (e != null) {
            return e;
        }
        synchronized (LibJfSupertypes.class) {
            if (enabled == null) {
                enabled = decide();
            }
            return enabled;
        }
    }

    private static boolean decide() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("libjf_supertype_index")) {
            return false;
        }
        try {
            LaunchPluginHandler handler = (LaunchPluginHandler) Internals.getField(Launcher.INSTANCE, Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            Map<?, ?> plugins = (Map<?, ?>) Internals.getField(handler, LaunchPluginHandler.class, "plugins", Map.class);
            List<ILaunchPluginService> unknown = new ArrayList<>();
            for (Map.Entry<?, ?> entry : plugins.entrySet()) {
                if (!KNOWN_PLUGINS.contains(String.valueOf(entry.getKey()))) {
                    unknown.add((ILaunchPluginService) entry.getValue());
                }
            }
            otherPlugins = List.copyOf(unknown);
            transformStore = (TransformStore) Internals.getField(Launcher.INSTANCE, Launcher.class, "transformStore", TransformStore.class);
            needsTransforming = Internals.lookup().findVirtual(TransformStore.class, "needsTransforming", MethodType.methodType(boolean.class, String.class));
            LOG.info("Answering LibJF's supertype lookups from the scan index");
            return true;
        } catch (Throwable t) {
            LOG.info("LibJF supertype shortcut off (launcher internals do not match expectations): {}", t.toString());
            return false;
        }
    }
}
