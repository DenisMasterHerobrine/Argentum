package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MixinMetadataPatch {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String HOOK = "argentum$hook";
    private static final String BI_FUNCTION = "java/util/function/BiFunction";
    private static final String HOOK_DESC = "Ljava/util/function/BiFunction;";
    private static final String APPLY_DESC = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String TRANSFORMER = "org/spongepowered/asm/mixin/transformer/";
    private static final String SERVICE = "org/spongepowered/asm/service/IMixinService";
    private static final String GSON = "org/spongepowered/include/com/google/gson/Gson";
    private static final String REFMAP = "org/spongepowered/asm/mixin/refmap/ReferenceMapper";
    private static final String STREAM_DESC = "(Ljava/lang/String;)Ljava/io/InputStream;";

    public static final String CONFIG = "org.spongepowered.asm.mixin.transformer.MixinConfig";
    public static final String REFERENCE_MAPPER = "org.spongepowered.asm.mixin.refmap.ReferenceMapper";
    public static final String CLASS_INFO = "org.spongepowered.asm.mixin.transformer.ClassInfo";

    private static final Map<String, Boolean> PATCHED = new ConcurrentHashMap<>();

    private MixinMetadataPatch() {}

    public static void apply() {
        if (!LaunchConfig.get().feature("parallel_mixin_metadata")) {
            return;
        }
        if (LoaderBackend.get().readsMixinsAhead()) {
            predefine(CONFIG, "org.spongepowered.asm.mixin.transformer.Config", MixinMetadataPatch::patchConfig, "config parsing (configs can be parsed ahead)");
            predefine(REFERENCE_MAPPER, "org.spongepowered.asm.mixin.refmap.IReferenceMapper", MixinMetadataPatch::patchRefmap,
                    "refmap parsing (refmaps can be parsed ahead)");
        }
        predefine(CLASS_INFO, "org.spongepowered.asm.mixin.transformer.Config", MixinMetadataPatch::patchClassInfo,
                "class metadata (can be made ahead)");
        predefine("org.spongepowered.asm.mixin.transformer.ClassInfo$Member", "org.spongepowered.asm.mixin.transformer.Config",
                MixinMetadataPatch::patchMember, "member names (joined instead of formatted)");
    }

    private static void predefine(String target, String anchor, UnaryOperator<byte[]> patcher, String what) {
        try {
            Class<?> mixins = Class.forName("org.spongepowered.asm.mixin.Mixins", false, MixinMetadataPatch.class.getClassLoader());
            if (Predefine.define(mixins.getClassLoader(), mixins.getModule(), target, anchor, patcher, LOG, what)) {
                PATCHED.put(target, true);
                LOG.info("Patched Mixin's {}", what);
            }
        } catch (Throwable t) {
            LOG.info("Could not patch Mixin's {}; it stays as is ({})", target, t.toString());
        }
    }

    public static boolean hook(String target, BiFunction<Object, Object, Object> hook) {
        if (!PATCHED.containsKey(target)) {
            return false;
        }
        try {
            Class<?> mixins = Class.forName("org.spongepowered.asm.mixin.Mixins", false, MixinMetadataPatch.class.getClassLoader());
            Class<?> c = Class.forName(target, false, mixins.getClassLoader());
            dev.denismasterherobrine.argentum.launch.Internals.setStatic(c, HOOK, BiFunction.class, hook);
            return true;
        } catch (Throwable t) {
            LOG.info("Could not set the hook of Mixin's {} ({})", target, t.toString());
            return false;
        }
    }

    public static boolean isPatched(String target) {
        return PATCHED.containsKey(target);
    }

    public static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        return owner.getDeclaredField(name);
    }

    private static ClassNode read(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        for (FieldNode f : node.fields) {
            if (f.name.equals(HOOK)) {
                return null;
            }
        }
        node.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE | Opcodes.ACC_SYNTHETIC, HOOK, HOOK_DESC, null, null));
        return node;
    }

    private static byte[] write(ClassNode node) {
        ClassWriter cw = new ClassWriter(0); // no frame recomputation: it would load classes
        node.accept(cw);
        return cw.toByteArray();
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        for (MethodNode m : node.methods) {
            if (m.name.equals(name) && m.desc.equals(desc) && (m.access & Opcodes.ACC_STATIC) != 0) {
                return m;
            }
        }
        return null;
    }

    private static MethodInsnNode only(MethodNode m, int opcode, String owner, String name, String desc) {
        MethodInsnNode found = null;
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof MethodInsnNode call && call.getOpcode() == opcode && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(desc)) {
                if (found != null) {
                    return null;
                }
                found = call;
            }
        }
        return found;
    }

    private static void addOpen(ClassNode node) {
        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$open",
                "(L" + SERVICE + ";Ljava/lang/String;)Ljava/io/InputStream;", null, null);
        Label ask = new Label();
        Label notStream = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, node.name, HOOK, HOOK_DESC);
        m.visitVarInsn(Opcodes.ASTORE, 2);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitJumpInsn(Opcodes.IFNULL, ask);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, BI_FUNCTION, "apply", APPLY_DESC, true);
        m.visitVarInsn(Opcodes.ASTORE, 3);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitTypeInsn(Opcodes.INSTANCEOF, "java/io/InputStream");
        m.visitJumpInsn(Opcodes.IFEQ, notStream);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitTypeInsn(Opcodes.CHECKCAST, "java/io/InputStream");
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(notStream);
        m.visitFrame(Opcodes.F_APPEND, 2, new Object[] {BI_FUNCTION, "java/lang/Object"}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitJumpInsn(Opcodes.IFNULL, ask);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(ask);
        m.visitFrame(Opcodes.F_CHOP, 1, null, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, SERVICE, "getResourceAsStream", STREAM_DESC, true);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 4);
        m.visitEnd();
        node.methods.add(m);
    }

    private static boolean redirectOpen(ClassNode node, MethodNode m) {
        MethodInsnNode open = only(m, Opcodes.INVOKEINTERFACE, SERVICE, "getResourceAsStream", STREAM_DESC);
        if (open == null) {
            return false;
        }
        m.instructions.set(open, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$open",
                "(L" + SERVICE + ";Ljava/lang/String;)Ljava/io/InputStream;", false));
        return true;
    }

    static byte[] patchConfig(byte[] original) {
        ClassNode node = read(original);
        if (node == null) {
            return null;
        }
        MethodNode create = method(node, "create", "(Ljava/lang/String;Lorg/spongepowered/asm/mixin/MixinEnvironment;"
                + "Lorg/spongepowered/asm/mixin/extensibility/IMixinConfigSource;)L" + TRANSFORMER + "Config;");
        if (create == null) {
            return null;
        }
        String fromJsonDesc = "(Ljava/io/Reader;Ljava/lang/Class;)Ljava/lang/Object;";
        MethodInsnNode fromJson = only(create, Opcodes.INVOKEVIRTUAL, GSON, "fromJson", fromJsonDesc);
        if (fromJson == null || !redirectOpen(node, create)) {
            return null;
        }
        boolean order = false;
        for (FieldNode f : node.fields) {
            if (f.name.equals("order") && f.desc.equals("I") && (f.access & Opcodes.ACC_STATIC) == 0) {
                order = true;
            }
        }
        if (!order) {
            return null;
        }
        InsnList call = new InsnList();
        call.add(new VarInsnNode(Opcodes.ALOAD, 0));
        create.instructions.insertBefore(fromJson, call);
        String parseDesc = "(L" + GSON + ";Ljava/io/Reader;Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;";
        create.instructions.set(fromJson, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$parse", parseDesc, false));
        create.maxStack = Math.max(create.maxStack, 6);
        addOpen(node);

        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$parse", parseDesc, null, null);
        Label noHook = new Label();
        Label have = new Label();
        Label done = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, node.name, HOOK, HOOK_DESC);
        m.visitVarInsn(Opcodes.ASTORE, 4);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitJumpInsn(Opcodes.IFNULL, noHook);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, BI_FUNCTION, "apply", APPLY_DESC, true);
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitLabel(noHook);
        m.visitFrame(Opcodes.F_APPEND, 2, new Object[] {BI_FUNCTION, "java/lang/Object"}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitJumpInsn(Opcodes.IFNONNULL, have);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, GSON, "fromJson", fromJsonDesc, false);
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitLabel(have);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitJumpInsn(Opcodes.IFNULL, done);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, BI_FUNCTION, "apply", APPLY_DESC, true);
        m.visitInsn(Opcodes.POP);
        m.visitLabel(done);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 6);
        m.visitEnd();
        node.methods.add(m);
        return write(node);
    }

    static byte[] patchRefmap(byte[] original) {
        ClassNode node = read(original);
        if (node == null) {
            return null;
        }
        MethodNode readMethod = method(node, "read", "(Ljava/lang/String;)L" + REFMAP + ";");
        String readJsonDesc = "(Ljava/io/Reader;)L" + REFMAP + ";";
        if (readMethod == null || method(node, "readJson", readJsonDesc) == null) {
            return null;
        }
        MethodInsnNode readJson = only(readMethod, Opcodes.INVOKESTATIC, REFMAP, "readJson", readJsonDesc);
        if (readJson == null || !redirectOpen(node, readMethod)) {
            return null;
        }
        readMethod.instructions.insertBefore(readJson, new VarInsnNode(Opcodes.ALOAD, 0));
        String desc = "(Ljava/io/Reader;Ljava/lang/String;)L" + REFMAP + ";";
        readMethod.instructions.set(readJson, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$read", desc, false));
        readMethod.maxStack = Math.max(readMethod.maxStack, 4);
        addOpen(node);

        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$read", desc, null, null);
        Label parse = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, node.name, HOOK, HOOK_DESC);
        m.visitVarInsn(Opcodes.ASTORE, 2);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitJumpInsn(Opcodes.IFNULL, parse);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, BI_FUNCTION, "apply", APPLY_DESC, true);
        m.visitVarInsn(Opcodes.ASTORE, 3);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitJumpInsn(Opcodes.IFNULL, parse);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitTypeInsn(Opcodes.CHECKCAST, REFMAP);
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(parse);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {BI_FUNCTION}, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, REFMAP, "readJson", readJsonDesc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 4);
        m.visitEnd();
        node.methods.add(m);
        return write(node);
    }

    static byte[] patchClassInfo(byte[] original) {
        ClassNode node = read(original);
        if (node == null) {
            return null;
        }
        String info = TRANSFORMER + "ClassInfo";
        String ctorDesc = "(Lorg/objectweb/asm/tree/ClassNode;)V";
        MethodNode forName = method(node, "forName", "(Ljava/lang/String;)L" + info + ";");
        if (forName == null) {
            return null;
        }
        MethodInsnNode ctor = only(forName, Opcodes.INVOKESPECIAL, info, "<init>", ctorDesc);
        AbstractInsnNode load = ctor == null ? null : previous(ctor);
        AbstractInsnNode dup = load == null ? null : previous(load);
        AbstractInsnNode create = dup == null ? null : previous(dup);
        if (create == null || load.getOpcode() != Opcodes.ALOAD || dup.getOpcode() != Opcodes.DUP || create.getOpcode() != Opcodes.NEW
                || !((TypeInsnNode) create).desc.equals(info)) {
            return null;
        }
        if (!unprofile(node, ctorDesc)) {
            return null;
        }
        forName.instructions.remove(create);
        forName.instructions.remove(dup);
        String desc = "(Lorg/objectweb/asm/tree/ClassNode;)L" + info + ";";
        forName.instructions.set(ctor, new MethodInsnNode(Opcodes.INVOKESTATIC, info, "argentum$of", desc, false));

        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$of", desc, null, null);
        Label make = new Label();
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, info, HOOK, HOOK_DESC);
        m.visitVarInsn(Opcodes.ASTORE, 1);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitJumpInsn(Opcodes.IFNULL, make);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, BI_FUNCTION, "apply", APPLY_DESC, true);
        m.visitVarInsn(Opcodes.ASTORE, 2);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitJumpInsn(Opcodes.IFNULL, make);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitTypeInsn(Opcodes.CHECKCAST, info);
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(make);
        m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {BI_FUNCTION}, 0, null);
        m.visitTypeInsn(Opcodes.NEW, info);
        m.visitInsn(Opcodes.DUP);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, info, "<init>", ctorDesc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 3);
        m.visitEnd();
        node.methods.add(m);
        return write(node);
    }

    private static final String PROFILER = "org/spongepowered/asm/util/perf/Profiler";
    private static final String SECTION = PROFILER + "$Section";
    public static final String WORKER_NAME = "argentum-mixin-prefetch-";

    private static boolean unprofile(ClassNode node, String ctorDesc) {
        MethodNode ctor = null;
        for (MethodNode m : node.methods) {
            if (m.name.equals("<init>") && m.desc.equals(ctorDesc)) {
                ctor = m;
            }
        }
        if (ctor == null) {
            return false;
        }
        String beginDesc = "(ILjava/lang/String;)L" + SECTION + ";";
        String endDesc = "()L" + SECTION + ";";
        String staticBegin = "(L" + PROFILER + ";ILjava/lang/String;)L" + SECTION + ";";
        String staticEnd = "(L" + SECTION + ";)L" + SECTION + ";";
        int begins = 0;
        int ends = 0;
        for (AbstractInsnNode insn : ctor.instructions.toArray()) {
            if (!(insn instanceof MethodInsnNode call) || !call.owner.startsWith(PROFILER)) {
                continue;
            }
            if (call.owner.equals(PROFILER) && call.name.equals("begin") && call.desc.equals(beginDesc) && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                ctor.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$begin", staticBegin, false));
                begins++;
            } else if (call.owner.equals(SECTION) && call.name.equals("end") && call.desc.equals(endDesc) && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                ctor.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$end", staticEnd, false));
                ends++;
            } else {
                return false;
            }
        }
        if (begins != 1 || ends == 0) {
            return false;
        }
        MethodNode begin = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$begin", staticBegin, null, null);
        Label profile = new Label();
        begin.visitCode();
        begin.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", false);
        begin.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "getName", "()Ljava/lang/String;", false);
        begin.visitLdcInsn(WORKER_NAME);
        begin.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "startsWith", "(Ljava/lang/String;)Z", false);
        begin.visitJumpInsn(Opcodes.IFEQ, profile);
        begin.visitInsn(Opcodes.ACONST_NULL);
        begin.visitInsn(Opcodes.ARETURN);
        begin.visitLabel(profile);
        begin.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        begin.visitVarInsn(Opcodes.ALOAD, 0);
        begin.visitVarInsn(Opcodes.ILOAD, 1);
        begin.visitVarInsn(Opcodes.ALOAD, 2);
        begin.visitMethodInsn(Opcodes.INVOKEVIRTUAL, PROFILER, "begin", beginDesc, false);
        begin.visitInsn(Opcodes.ARETURN);
        begin.visitMaxs(3, 3);
        begin.visitEnd();
        node.methods.add(begin);
        MethodNode end = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$end", staticEnd, null, null);
        Label leave = new Label();
        end.visitCode();
        end.visitVarInsn(Opcodes.ALOAD, 0);
        end.visitJumpInsn(Opcodes.IFNONNULL, leave);
        end.visitInsn(Opcodes.ACONST_NULL);
        end.visitInsn(Opcodes.ARETURN);
        end.visitLabel(leave);
        end.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        end.visitVarInsn(Opcodes.ALOAD, 0);
        end.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SECTION, "end", endDesc, false);
        end.visitInsn(Opcodes.ARETURN);
        end.visitMaxs(1, 1);
        end.visitEnd();
        node.methods.add(end);
        return true;
    }

    private static AbstractInsnNode previous(AbstractInsnNode insn) {
        AbstractInsnNode p = insn.getPrevious();
        while (p != null && p.getOpcode() < 0) {
            p = p.getPrevious();
        }
        return p;
    }

    private static final String METHOD_FORMAT = "%s%s";
    private static final String FIELD_FORMAT = "%s:%s";

    static byte[] patchMember(byte[] original) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        MethodNode toString = null;
        for (MethodNode m : node.methods) {
            if (m.name.equals("toString") && m.desc.equals("()Ljava/lang/String;")) {
                toString = m;
            }
        }
        String formatDesc = "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;";
        MethodInsnNode format = toString == null ? null : only(toString, Opcodes.INVOKESTATIC, "java/lang/String", "format", formatDesc);
        if (format == null) {
            return null;
        }
        toString.instructions.set(format, new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "argentum$join", formatDesc, false));
        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "argentum$join", formatDesc, null, null);
        Label full = new Label();
        Label field = new Label();
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitInsn(Opcodes.ARRAYLENGTH);
        m.visitInsn(Opcodes.ICONST_2);
        m.visitJumpInsn(Opcodes.IF_ICMPNE, full);
        for (int i = 0; i < 2; i++) {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitInsn(Opcodes.ICONST_0 + i);
            m.visitInsn(Opcodes.AALOAD);
            m.visitTypeInsn(Opcodes.INSTANCEOF, "java/lang/String");
            m.visitJumpInsn(Opcodes.IFEQ, full);
        }
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitLdcInsn(METHOD_FORMAT);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(Opcodes.IFEQ, field);
        arg(m, 0);
        arg(m, 1);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(field);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitLdcInsn(FIELD_FORMAT);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(Opcodes.IFEQ, full);
        arg(m, 0);
        m.visitLdcInsn(":");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
        arg(m, 1);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(full);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "format", formatDesc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 2);
        m.visitEnd();
        node.methods.add(m);
        return write(node);
    }

    private static void arg(MethodNode m, int index) {
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitInsn(Opcodes.ICONST_0 + index);
        m.visitInsn(Opcodes.AALOAD);
        m.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/String");
    }
}
