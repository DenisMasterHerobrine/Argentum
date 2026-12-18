package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EventBusLockHelperPatch {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String TARGET = "net.neoforged.bus.LockHelper";
    private static final String ANCHOR = "net.neoforged.bus.LogMarkers";
    private static final String MAP = "java/util/Map";
    private static final String MAP_DESC = "Ljava/util/Map;";
    private static final String CHM = "java/util/concurrent/ConcurrentHashMap";

    private EventBusLockHelperPatch() {}

    public static void apply() {
        if (!LaunchConfig.get().feature("event_bus_patch")) {
            return;
        }
        try {
            Class<?> anchor = Class.forName(ANCHOR, false, EventBusLockHelperPatch.class.getClassLoader());
            if (Predefine.define(anchor.getClassLoader(), anchor.getModule(), TARGET, ANCHOR, EventBusLockHelperPatch::patch, LOG, "listener caches")) {
                LOG.info("Patched the event bus's LockHelper (reads use a concurrent map instead of a copy rebuilt after every new listener)");
            }
        } catch (Throwable t) {
            LOG.warn("Could not patch the event bus's LockHelper; it stays as is", t);
        }
    }

    static byte[] patch(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        String owner = node.name;
        if (!hasField(node, "backingMap", MAP_DESC) || !hasField(node, "readOnlyView", MAP_DESC)) {
            return null;
        }
        MethodNode ctor = null;
        MethodNode readMap = null;
        for (MethodNode m : node.methods) {
            if (m.name.equals("<init>") && m.desc.equals("(Ljava/util/function/IntFunction;)V")) {
                ctor = m;
            } else if (m.name.equals("getReadMap") && m.desc.equals("()" + MAP_DESC) && (m.access & Opcodes.ACC_STATIC) == 0) {
                readMap = m;
            }
        }
        if (ctor == null || readMap == null) {
            return null;
        }

        AbstractInsnNode store = null;
        for (AbstractInsnNode insn : ctor.instructions) {
            if (insn.getOpcode() == Opcodes.PUTFIELD && insn instanceof FieldInsnNode f && f.owner.equals(owner) && f.name.equals("backingMap")) {
                if (store != null) {
                    return null;
                }
                store = insn;
            }
        }
        if (store == null || store.getPrevious() == null || store.getPrevious().getOpcode() != Opcodes.CHECKCAST
                || !((TypeInsnNode) store.getPrevious()).desc.equals(MAP)) {
            return null;
        }
        InsnList replace = new InsnList();
        replace.add(new InsnNode(Opcodes.POP));
        replace.add(new TypeInsnNode(Opcodes.NEW, CHM));
        replace.add(new InsnNode(Opcodes.DUP));
        replace.add(new IntInsnNode(Opcodes.BIPUSH, 32));
        replace.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, CHM, "<init>", "(I)V", false));
        ctor.instructions.insertBefore(store, replace);
        ctor.maxStack = Math.max(ctor.maxStack, 4);

        readMap.instructions.clear();
        readMap.tryCatchBlocks.clear();
        if (readMap.localVariables != null) {
            readMap.localVariables.clear();
        }
        readMap.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        readMap.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner, "backingMap", MAP_DESC));
        readMap.instructions.add(new InsnNode(Opcodes.ARETURN));
        readMap.maxStack = 1;
        readMap.maxLocals = 1;

        // No frame recomputation: it would load classes.
        ClassWriter cw = new ClassWriter(0);
        node.accept(cw);
        return cw.toByteArray();
    }

    private static boolean hasField(ClassNode node, String name, String desc) {
        for (FieldNode f : node.fields) {
            if (f.name.equals(name) && f.desc.equals(desc)) {
                return true;
            }
        }
        return false;
    }
}
