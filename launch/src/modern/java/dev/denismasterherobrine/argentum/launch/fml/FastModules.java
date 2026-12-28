package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.layer.FastResolver;
import dev.denismasterherobrine.argentum.launch.patch.Hooks;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// The JDK resolves empty stand-ins for the mods' modules; the class loader's constructor then gets the real, quickly resolved configuration.
final class FastModules {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/layer");
    private static final String PACKAGE = "net.neoforged.fml.classloading.";
    private static final String LOADER = PACKAGE + "ModuleClassLoader";
    private static final String INFO = LOADER + "$ModuleInfo";
    private static final String FINDER = PACKAGE + "JarContentsModuleFinder";
    private static final String REFERENCE = "java/lang/module/ModuleReference";

    private static MethodHandle configurationOf;
    private static volatile Real real;
    private static Configuration filled;

    private record Real(ModuleFinder finder, List<String> names) {}

    private FastModules() {}

    static void install(LaunchConfig config) {
        if (!config.feature("fast_module_resolution")) {
            return;
        }
        try {
            FastResolver.probe();
            Class<?> loader = Class.forName(LOADER, false, FastModules.class.getClassLoader());
            configurationOf = Internals.lookup().findGetter(loader, "configuration", Configuration.class);
            if (!configurationKnownFirst(loader)) {
                LOG.info("The loader's module class loader does not have the expected shape; the JDK resolves the modules");
                return;
            }
            // The finder last: without the other class it must not hand out stand-ins.
            if (Hooks.define(loader, INFO, FastModules::patchInfo, FastModules::realReference, LOG, "module resolution")
                    && Hooks.define(loader, FINDER, FastModules::patchFinder, FastModules::standIns, LOG, "module resolution")) {
                LOG.info("Installed fast module resolution for the game's modules");
            }
        } catch (Throwable t) {
            LOG.warn("Fast module resolution unavailable (the loader or the JDK do not match expectations); the JDK resolver is used", t);
        }
    }

    // Called at the end of the finder's constructor: {finder}.
    @SuppressWarnings("unchecked")
    private static Object standIns(Object arguments) {
        try {
            Object finder = ((Object[]) arguments)[0];
            Map<String, ModuleReference> jars = (Map<String, ModuleReference>) Internals.getField(finder, finder.getClass(), "jars", Map.class);
            if (real != null || jars.getClass() != HashMap.class) {
                return null;
            }
            long start = System.nanoTime();
            Real found = new Real(new MapFinder(Map.copyOf(jars)), List.copyOf(jars.keySet()));
            List<Configuration> parents = List.of(ModuleLayer.boot().configuration());
            Configuration tried = FastResolver.resolve(found.finder(), parents, found.names(), null);
            if (tried == null) {
                StartupTimeline.mark("layer.game.resolve: not applicable, JDK resolver used");
                LOG.info("Fast module resolution does not apply to these mods; using the JDK resolver");
                return null;
            }
            if (LaunchConfig.get().verify) {
                FastResolver.verify(tried, Configuration.resolveAndBind(found.finder(), parents, ModuleFinder.of(), found.names()));
            }
            Map<String, ModuleReference> standIns = new HashMap<>();
            for (Map.Entry<String, ModuleReference> jar : jars.entrySet()) {
                standIns.put(jar.getKey(), new StandIn(ModuleDescriptor.newModule(jar.getKey()).build(), jar.getValue()));
            }
            real = found;
            jars.putAll(standIns);
            StartupTimeline.mark(String.format("layer.game.resolve (fast, %d modules, %.0f ms)", jars.size(), (System.nanoTime() - start) / 1e6));
        } catch (Throwable t) {
            LOG.warn("Fast module resolution failed; the JDK resolver is used", t);
        }
        return null;
    }

    // Called at the start of each ModuleInfo's constructor: {class loader, reference}. The loader's configuration field is set by then, nothing has read what it reads.
    private static synchronized Object realReference(Object arguments) {
        Object[] args = (Object[]) arguments;
        if (!(args[1] instanceof StandIn standIn)) {
            return args[1];
        }
        try {
            Configuration configuration = (Configuration) configurationOf.invoke((ClassLoader) args[0]);
            if (filled != configuration) {
                if (FastResolver.resolve(real.finder(), configuration.parents(), real.names(), configuration) == null) {
                    throw new IllegalStateException("the modules resolved differently the second time");
                }
                filled = configuration;
            }
        } catch (Throwable t) {
            throw new IllegalStateException("Argentum could not finish resolving the mods' modules; set fast_module_resolution=false in config/argentum-launch.toml", t);
        }
        return standIn.real;
    }

    private static final class StandIn extends ModuleReference {
        final ModuleReference real;

        StandIn(ModuleDescriptor descriptor, ModuleReference real) {
            super(descriptor, real.location().orElse(null));
            this.real = real;
        }

        @Override
        public ModuleReader open() {
            throw new IllegalStateException("not a module to read");
        }
    }

    private record MapFinder(Map<String, ModuleReference> modules) implements ModuleFinder {
        @Override
        public Optional<ModuleReference> find(String name) {
            return Optional.ofNullable(this.modules.get(name));
        }

        @Override
        public Set<ModuleReference> findAll() {
            return Set.copyOf(this.modules.values());
        }
    }

    private static boolean configurationKnownFirst(Class<?> loader) throws Exception {
        ClassNode node;
        try (InputStream in = loader.getClassLoader().getResourceAsStream(LOADER.replace('.', '/') + ".class")) {
            if (in == null) {
                return false;
            }
            node = Hooks.read(in.readAllBytes());
        }
        int makers = 0;
        for (MethodNode m : node.methods) {
            boolean assigned = false;
            boolean readsSeen = false;
            for (AbstractInsnNode insn : m.instructions) {
                if (insn.getOpcode() == Opcodes.PUTFIELD && insn instanceof FieldInsnNode f && f.owner.equals(node.name) && f.name.equals("configuration")) {
                    assigned = true;
                } else if (insn instanceof MethodInsnNode call && call.owner.equals("java/lang/module/ResolvedModule") && call.name.equals("reads")) {
                    readsSeen = true;
                } else if (insn instanceof MethodInsnNode call && call.owner.equals(node.name + "$ModuleInfo") && call.name.equals("<init>")) {
                    if (!m.name.equals("<init>") || !assigned || readsSeen) {
                        return false;
                    }
                    makers++;
                }
            }
        }
        return makers == 1;
    }

    private static byte[] patchInfo(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode constructor = onlyConstructor(node, "(Ljava/lang/ClassLoader;Ljava/lang/String;L" + REFERENCE + ";)V");
        if (constructor == null) {
            return null;
        }
        InsnList start = Hooks.call(node, 1, 3);
        start.add(new TypeInsnNode(Opcodes.CHECKCAST, REFERENCE));
        start.add(new VarInsnNode(Opcodes.ASTORE, 3));
        constructor.instructions.insert(start);
        constructor.maxStack = Math.max(constructor.maxStack, 5);
        return Hooks.write(node);
    }

    private static byte[] patchFinder(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode constructor = onlyConstructor(node, "(Ljava/util/Collection;)V");
        if (constructor == null || !Hooks.hasField(node, "jars", "Ljava/util/Map;")) {
            return null;
        }
        AbstractInsnNode end = null;
        for (AbstractInsnNode insn : constructor.instructions) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                if (end != null) {
                    return null;
                }
                end = insn;
            }
        }
        if (end == null) {
            return null;
        }
        InsnList call = Hooks.call(node, 0);
        call.add(new InsnNode(Opcodes.POP));
        constructor.instructions.insertBefore(end, call);
        constructor.maxStack = Math.max(constructor.maxStack, 5);
        return Hooks.write(node);
    }

    private static MethodNode onlyConstructor(ClassNode node, String desc) {
        MethodNode found = null;
        for (MethodNode m : node.methods) {
            if (m.name.equals("<init>")) {
                if (found != null || !m.desc.equals(desc)) {
                    return null;
                }
                found = m;
            }
        }
        return found;
    }
}
