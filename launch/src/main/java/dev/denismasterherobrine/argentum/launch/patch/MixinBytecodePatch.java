package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MixinBytecodePatch {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String TARGET = "org.spongepowered.asm.util.Bytecode";
    private static final String ANCHOR = "org.spongepowered.asm.util.Constants";
    private static final String METHOD = "getOpcodeName";
    private static final String DESC = "(ILjava/lang/String;I)Ljava/lang/String;";
    private static final String UNCACHED = "argentum$getOpcodeNameUncached";
    private static final String CACHE = "argentum$opcodeNames";
    private static final String CHM = "java/util/concurrent/ConcurrentHashMap";

    private MixinBytecodePatch() {}

    public static void apply() {
        if (!LaunchConfig.get().feature("mixin_internals_patch")) {
            return;
        }
        predefine(TARGET, ANCHOR, MixinBytecodePatch::patch,
                "opcode name lookup (memoized instead of reflecting over ASM's Opcodes on every call)");
        predefine(METHOD_MAPPER, METHOD_MAPPER_ANCHOR, MixinBytecodePatch::patchMethodMapper,
                "class id lookup of handler names (a map instead of a linear search over every mixin class seen so far)");
    }

    private static void predefine(String target, String anchorName, java.util.function.UnaryOperator<byte[]> patcher, String what) {
        try {
            Class<?> mixins = Class.forName("org.spongepowered.asm.mixin.Mixins", false, MixinBytecodePatch.class.getClassLoader());
            if (Predefine.define(mixins.getClassLoader(), mixins.getModule(), target, anchorName, patcher, LOG, what)) {
                LOG.info("Patched Mixin's {}", what);
            }
        } catch (Throwable t) {
            LOG.warn("Could not patch Mixin's {}; it stays as is", target, t);
        }
    }

    private static final String METHOD_MAPPER = "org.spongepowered.asm.mixin.transformer.MethodMapper";
    private static final String METHOD_MAPPER_ANCHOR = "org.spongepowered.asm.mixin.transformer.Config";
    private static final String UID_MAP = "argentum$classUids";

    static byte[] patchMethodMapper(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        MethodNode target = null;
        boolean finagle = false;
        for (MethodNode m : node.methods) {
            if (m.name.equals("getClassUID") && m.desc.equals("(Ljava/lang/String;)Ljava/lang/String;")) {
                target = m;
            } else if (m.name.equals("finagle") && m.desc.equals("(I)Ljava/lang/String;") && (m.access & Opcodes.ACC_STATIC) != 0) {
                finagle = true;
            }
        }
        boolean classesField = false;
        for (FieldNode f : node.fields) {
            if (f.name.equals("classes") && f.desc.equals("Ljava/util/List;") && (f.access & Opcodes.ACC_STATIC) != 0) {
                classesField = true;
            }
            if (f.name.equals(UID_MAP)) {
                return null;
            }
        }
        if (target == null || !finagle || !classesField || (target.access & Opcodes.ACC_STATIC) == 0) {
            return null;
        }
        boolean indexOf = false;
        for (var insn : target.instructions) {
            if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call && call.name.equals("indexOf")) {
                indexOf = true;
            }
        }
        if (!indexOf) {
            return null;
        }
        String owner = node.name;
        node.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, UID_MAP, "Ljava/util/HashMap;", null, null));
        MethodNode m = new MethodNode(target.access, target.name, target.desc, target.signature, null);
        Label haveMap = new Label();
        Label known = new Label();
        Label result = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, owner, UID_MAP, "Ljava/util/HashMap;");
        m.visitVarInsn(Opcodes.ASTORE, 1);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitJumpInsn(Opcodes.IFNONNULL, haveMap);
        m.visitTypeInsn(Opcodes.NEW, "java/util/HashMap");
        m.visitInsn(Opcodes.DUP);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/util/HashMap", "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ASTORE, 1);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitFieldInsn(Opcodes.PUTSTATIC, owner, UID_MAP, "Ljava/util/HashMap;");
        m.visitLabel(haveMap);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {"java/util/HashMap"}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/HashMap", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        m.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Integer");
        m.visitVarInsn(Opcodes.ASTORE, 2);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitJumpInsn(Opcodes.IFNONNULL, known);
        m.visitFieldInsn(Opcodes.GETSTATIC, owner, "classes", "Ljava/util/List;");
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/List", "size", "()I", true);
        m.visitVarInsn(Opcodes.ISTORE, 3);
        m.visitFieldInsn(Opcodes.GETSTATIC, owner, "classes", "Ljava/util/List;");
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z", true);
        m.visitInsn(Opcodes.POP);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ILOAD, 3);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/HashMap", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        m.visitInsn(Opcodes.POP);
        m.visitJumpInsn(Opcodes.GOTO, result);
        m.visitLabel(known);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {"java/lang/Integer"}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I", false);
        m.visitVarInsn(Opcodes.ISTORE, 3);
        m.visitLabel(result);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {Opcodes.INTEGER}, 0, null);
        m.visitVarInsn(Opcodes.ILOAD, 3);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, owner, "finagle", "(I)Ljava/lang/String;", false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(4, 4);
        m.visitEnd();
        node.methods.set(node.methods.indexOf(target), m);
        ClassWriter cw = new ClassWriter(0);
        node.accept(cw);
        return cw.toByteArray();
    }

    static byte[] patch(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        MethodNode target = null;
        for (MethodNode m : node.methods) {
            if (m.name.equals(METHOD) && m.desc.equals(DESC)) {
                target = m;
            }
            if (m.name.equals(UNCACHED)) {
                return null;
            }
        }
        if (target == null || (target.access & Opcodes.ACC_STATIC) == 0 || (target.access & Opcodes.ACC_PRIVATE) == 0) {
            return null;
        }
        target.name = UNCACHED;
        node.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE | Opcodes.ACC_SYNTHETIC, CACHE, "L" + CHM + ";", null, null));

        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, METHOD, DESC, null, null);
        Label haveCache = new Label();
        Label haveName = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, node.name, CACHE, "L" + CHM + ";");
        m.visitVarInsn(Opcodes.ASTORE, 3);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitJumpInsn(Opcodes.IFNONNULL, haveCache);
        m.visitTypeInsn(Opcodes.NEW, CHM);
        m.visitInsn(Opcodes.DUP);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, CHM, "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ASTORE, 3);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitFieldInsn(Opcodes.PUTSTATIC, node.name, CACHE, "L" + CHM + ";");
        m.visitLabel(haveCache);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {CHM}, 0, null);
        m.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder");
        m.visitInsn(Opcodes.DUP);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
        m.visitIntInsn(Opcodes.BIPUSH, ':');
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(C)Ljava/lang/StringBuilder;", false);
        m.visitVarInsn(Opcodes.ILOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(I)Ljava/lang/StringBuilder;", false);
        m.visitIntInsn(Opcodes.BIPUSH, ':');
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(C)Ljava/lang/StringBuilder;", false);
        m.visitVarInsn(Opcodes.ILOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(I)Ljava/lang/StringBuilder;", false);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        m.visitVarInsn(Opcodes.ASTORE, 4);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CHM, "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        m.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/String");
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitJumpInsn(Opcodes.IFNONNULL, haveName);
        m.visitVarInsn(Opcodes.ILOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ILOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, node.name, UNCACHED, DESC, false);
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CHM, "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        m.visitInsn(Opcodes.POP);
        m.visitLabel(haveName);
        m.visitFrame(Opcodes.F_APPEND, 2, new Object[] {"java/lang/String", "java/lang/String"}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(4, 6);
        m.visitEnd();
        node.methods.add(m);

        // No frame recomputation: it would load classes.
        ClassWriter cw = new ClassWriter(0);
        node.accept(cw);
        return cw.toByteArray();
    }
}
