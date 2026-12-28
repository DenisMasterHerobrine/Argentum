package dev.denismasterherobrine.argentum.launch.patch;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.discovery.EarlyJars;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.List;
import java.util.function.UnaryOperator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ServiceModPatches {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String SELF = "dev/denismasterherobrine/argentum/launch/patch/ServiceModPatches";

    private ServiceModPatches() {}

    public static void apply() {
        LaunchConfig config = LaunchConfig.get();
        if (config.disabled || !config.feature("mod_service_fixes") || !Internals.available()) {
            return;
        }
        patch("Crash Assistant", "dev.kostromdan.mods.crash_assistant.core_mod.services.CrashAssistantTransformationService",
                "dev.kostromdan.mods.crash_assistant.core_mod.services.CrashAssistantDependencyLocator",
                ServiceModPatches::patchCrashAssistant, "helper process start (now on its own thread)");
        if (config.feature("parallel_mod_discovery")) {
            patch("Connector", "org.sinytra.connector.locator.FabricModsDiscoverer", "org.sinytra.connector.locator.ConnectorLocator$SimpleModInfo",
                    ServiceModPatches::patchConnector, "search for Fabric mods (jars already opened are not opened again)");
        }
        jasionePatched = patch("Jasione", "me.decce.jasione.service.transform.CommonTransformer", "me.decce.jasione.service.transform.SourceValueEx",
                ServiceModPatches::patchJasione, "rewriting of values() calls (an enum's own class is left alone)");
    }

    private static volatile boolean jasionePatched;

    public static boolean jasionePatched() {
        return jasionePatched;
    }

    private static boolean patch(String mod, String target, String anchor, UnaryOperator<byte[]> patcher, String what) {
        try {
            Module module = serviceModule(target.substring(0, target.lastIndexOf('.')));
            if (module == null) {
                return false;
            }
            if (mod.equals("Crash Assistant")) {
                crashAssistantLoader = module.getClassLoader();
            }
            Predefine.makeReadable(module);
            if (Predefine.define(module.getClassLoader(), module, target, anchor, patcher, LOG, what)) {
                LOG.info("Patched {}'s {}", mod, what);
                return true;
            }
        } catch (Throwable t) {
            LOG.info("{} stays unpatched ({})", target, t.toString());
        }
        return false;
    }

    private static byte[] patchJasione(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("isSafe") || (m.access & Opcodes.ACC_STATIC) == 0
                    || !m.desc.equals("(Lorg/objectweb/asm/tree/MethodNode;Ljava/lang/String;Lorg/objectweb/asm/tree/MethodInsnNode;)Z")) {
                continue;
            }
            MethodNode head = new MethodNode();
            Label other = new Label();
            head.visitVarInsn(Opcodes.ALOAD, 2);
            head.visitFieldInsn(Opcodes.GETFIELD, "org/objectweb/asm/tree/MethodInsnNode", "owner", "Ljava/lang/String;");
            head.visitVarInsn(Opcodes.ALOAD, 1);
            head.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
            head.visitJumpInsn(Opcodes.IFEQ, other);
            head.visitInsn(Opcodes.ICONST_0);
            head.visitInsn(Opcodes.IRETURN);
            head.visitLabel(other);
            head.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
            if (startsWithFrame(m)) {
                return null;
            }
            m.instructions.insert(head.instructions);
            m.maxStack = Math.max(m.maxStack, 2);
            ClassWriter cw = new ClassWriter(0);
            node.accept(cw);
            return cw.toByteArray();
        }
        return null;
    }

    private static boolean startsWithFrame(MethodNode m) {
        for (var first = m.instructions.getFirst(); first != null && first.getOpcode() < 0; first = first.getNext()) {
            if (first instanceof org.objectweb.asm.tree.FrameNode) {
                return true;
            }
        }
        return false;
    }

    private static final String HELPER = "dev/kostromdan/mods/crash_assistant/common_config/loading_utils/JarInJarHelper";
    private static volatile ClassLoader crashAssistantLoader;
    private static volatile Thread crashAssistantThread;

    private static byte[] patchCrashAssistant(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        int launches = 0;
        int checks = 0;
        for (MethodNode m : node.methods) {
            if (!m.name.equals("<init>") || !m.desc.equals("()V")) {
                continue;
            }
            for (var insn : m.instructions) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC || !call.owner.equals(HELPER)) {
                    continue;
                }
                if (call.name.equals("launchCrashAssistantApp") && call.desc.equals("(Ljava/lang/String;)V")) {
                    launches++;
                } else if (call.name.equals("checkDuplicatedCrashAssistantMod") && call.desc.equals("(Z)Ljava/util/List;")
                        && insn.getNext() != null && insn.getNext().getOpcode() == Opcodes.POP) {
                    checks++;
                } else {
                    return null;
                }
                call.owner = SELF;
                call.itf = false;
            }
        }
        if (launches != 1 || checks != 1) {
            return null;
        }
        ClassWriter cw = new ClassWriter(0);
        node.accept(cw);
        return cw.toByteArray();
    }

    public static void launchCrashAssistantApp(String launchTarget) throws Throwable {
        MethodHandle launch = helper("launchCrashAssistantApp", MethodType.methodType(void.class, String.class));
        Thread thread = new Thread(() -> {
            try {
                launch.invoke(launchTarget);
            } catch (Throwable t) {
                LOG.error("Crash Assistant could not be started", t);
            }
        }, "Crash Assistant start");
        thread.start();
        crashAssistantThread = thread;
    }

    public static List<?> checkDuplicatedCrashAssistantMod(boolean crash) throws Throwable {
        MethodHandle check = helper("checkDuplicatedCrashAssistantMod", MethodType.methodType(List.class, boolean.class));
        Thread before = crashAssistantThread;
        Thread thread = new Thread(() -> {
            try {
                if (before != null) {
                    before.join();
                }
                List<?> ignored = (List<?>) check.invoke(crash);
            } catch (Throwable t) {
                LOG.error("Crash Assistant could not check for duplicates of itself", t);
            }
        }, "Crash Assistant check");
        thread.start();
        return List.of();
    }

    private static MethodHandle helper(String name, MethodType type) throws Throwable {
        Class<?> helper = Class.forName(HELPER.replace('/', '.'), true, crashAssistantLoader);
        return Internals.lookup().findStatic(helper, name, type);
    }

    private static byte[] patchConnector(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("isFabricModJar") || !m.desc.equals("(Ljava/nio/file/Path;)Z") || (m.access & Opcodes.ACC_STATIC) == 0) {
                continue;
            }
            MethodNode head = new MethodNode();
            Label ask = new Label();
            head.visitVarInsn(Opcodes.ALOAD, 0);
            head.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "isNeoForgeMod", "(Ljava/nio/file/Path;)Z", false);
            head.visitJumpInsn(Opcodes.IFEQ, ask);
            head.visitInsn(Opcodes.ICONST_0);
            head.visitInsn(Opcodes.IRETURN);
            head.visitLabel(ask);
            head.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
            if (startsWithFrame(m)) {
                return null;
            }
            m.instructions.insert(head.instructions);
            m.maxStack = Math.max(m.maxStack, 1);
            ClassWriter cw = new ClassWriter(0);
            node.accept(cw);
            return cw.toByteArray();
        }
        return null;
    }

    public static boolean isNeoForgeMod(Path jar) {
        return EarlyJars.isPlainNeoForgeMod(jar);
    }

    private static Module serviceModule(String packageName) {
        ModuleLayer layer = Launcher.INSTANCE.findLayerManager().flatMap(m -> m.getLayer(IModuleLayerManager.Layer.SERVICE)).orElse(null);
        if (layer == null) {
            return null;
        }
        for (Module m : layer.modules()) {
            if (m.getPackages().contains(packageName)) {
                return m;
            }
        }
        return null;
    }
}
