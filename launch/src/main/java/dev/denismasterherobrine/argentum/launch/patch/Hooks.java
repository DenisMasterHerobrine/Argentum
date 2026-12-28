package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;

// The loader's libraries cannot see Argentum's classes: a patched class calls a function kept in a field of its own.
public final class Hooks {
    private static final String FIELD = "argentum$hook";
    private static final String DESC = "Ljava/util/function/Function;";

    private Hooks() {}

    // False if the class stays as it is. The hook is set at once: a patched class does not work without it.
    public static boolean define(Class<?> neighbour, String target, UnaryOperator<byte[]> patcher, Function<Object, Object> hook, Logger log, String what)
            throws Throwable {
        if (!Predefine.define(neighbour.getClassLoader(), neighbour.getModule(), target, neighbour.getName(), patcher, log, what)) {
            return false;
        }
        Internals.setStatic(Class.forName(target, false, neighbour.getClassLoader()), FIELD, Function.class, hook);
        return true;
    }

    public static ClassNode read(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    public static byte[] write(ClassNode node) {
        node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, FIELD, DESC, null, null));
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static MethodNode method(ClassNode node, String name, String desc) {
        for (MethodNode m : node.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                return m;
            }
        }
        return null;
    }

    public static boolean hasField(ClassNode node, String name, String desc) {
        return node.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc));
    }

    // Leaves the hook's result for an array of the given local variables on the stack. Needs a stack of five.
    public static InsnList call(ClassNode node, int... variables) {
        InsnList call = new InsnList();
        call.add(new FieldInsnNode(Opcodes.GETSTATIC, node.name, FIELD, DESC));
        call.add(new InsnNode(Opcodes.ICONST_0 + variables.length));
        call.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        for (int i = 0; i < variables.length; i++) {
            call.add(new InsnNode(Opcodes.DUP));
            call.add(new InsnNode(Opcodes.ICONST_0 + i));
            call.add(new VarInsnNode(Opcodes.ALOAD, variables[i]));
            call.add(new InsnNode(Opcodes.AASTORE));
        }
        call.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        return call;
    }

    // The whole method: return hook(variables). For a void method, returned is null.
    public static void replace(ClassNode node, MethodNode method, String returned, int... variables) {
        method.instructions.clear();
        method.tryCatchBlocks.clear();
        method.localVariables = null;
        method.instructions.add(call(node, variables));
        if (returned == null) {
            method.instructions.add(new InsnNode(Opcodes.POP));
            method.instructions.add(new InsnNode(Opcodes.RETURN));
        } else {
            method.instructions.add(new TypeInsnNode(Opcodes.CHECKCAST, returned));
            method.instructions.add(new InsnNode(Opcodes.ARETURN));
        }
        method.maxStack = 5;
    }

    // Calls the hook with the given local variables before the method does anything.
    public static void tellFirst(ClassNode node, MethodNode method, int... variables) {
        InsnList call = call(node, variables);
        call.add(new InsnNode(Opcodes.POP));
        method.instructions.insert(call);
        method.maxStack = Math.max(method.maxStack, 5);
    }

    // False if the method does not end in one place.
    public static boolean tellAtEnd(ClassNode node, MethodNode method, int... variables) {
        AbstractInsnNode end = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                if (end != null) {
                    return false;
                }
                end = insn;
            }
        }
        if (end == null) {
            return false;
        }
        InsnList call = call(node, variables);
        call.add(new InsnNode(Opcodes.POP));
        method.instructions.insertBefore(end, call);
        method.maxStack = Math.max(method.maxStack, 5);
        return true;
    }

    // Returns what the hook answers to {this, arguments}; the method itself runs if that is null. For int, boolean and object types.
    public static void askFirst(ClassNode node, MethodNode method) {
        askFirst(node, method, false);
    }

    // orNull, for methods that return an object: the hook answers with itself when the method is to return null.
    public static void askFirst(ClassNode node, MethodNode method, boolean orNull) {
        Type[] arguments = Type.getArgumentTypes(method.desc);
        InsnList ask = new InsnList();
        ask.add(new FieldInsnNode(Opcodes.GETSTATIC, node.name, FIELD, DESC));
        ask.add(new InsnNode(Opcodes.ICONST_0 + arguments.length + 1));
        ask.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        for (int i = 0; i <= arguments.length; i++) {
            ask.add(new InsnNode(Opcodes.DUP));
            ask.add(new InsnNode(Opcodes.ICONST_0 + i));
            Type type = i == 0 ? Type.getObjectType(node.name) : arguments[i - 1];
            ask.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD), i));
            if (type.getSort() < Type.ARRAY) {
                String box = type == Type.BOOLEAN_TYPE ? "java/lang/Boolean" : "java/lang/Integer";
                ask.add(new MethodInsnNode(Opcodes.INVOKESTATIC, box, "valueOf", "(" + type.getDescriptor() + ")L" + box + ";", false));
            }
            ask.add(new InsnNode(Opcodes.AASTORE));
        }
        ask.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        LabelNode own = new LabelNode();
        ask.add(new InsnNode(Opcodes.DUP));
        ask.add(new JumpInsnNode(Opcodes.IFNULL, own));
        Type returned = Type.getReturnType(method.desc);
        if (orNull) {
            LabelNode answered = new LabelNode();
            ask.add(new InsnNode(Opcodes.DUP));
            ask.add(new FieldInsnNode(Opcodes.GETSTATIC, node.name, FIELD, DESC));
            ask.add(new JumpInsnNode(Opcodes.IF_ACMPNE, answered));
            ask.add(new InsnNode(Opcodes.ACONST_NULL));
            ask.add(new InsnNode(Opcodes.ARETURN));
            ask.add(answered);
            ask.add(new FrameNode(Opcodes.F_SAME1, 0, null, 1, new Object[] {"java/lang/Object"}));
        }
        if (returned == Type.BOOLEAN_TYPE) {
            ask.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Boolean"));
            ask.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false));
        } else {
            ask.add(new TypeInsnNode(Opcodes.CHECKCAST, returned.getInternalName()));
        }
        ask.add(new InsnNode(returned.getOpcode(Opcodes.IRETURN)));
        ask.add(own);
        ask.add(new FrameNode(Opcodes.F_SAME1, 0, null, 1, new Object[] {"java/lang/Object"}));
        ask.add(new InsnNode(Opcodes.POP));
        method.instructions.insert(ask);
        method.maxStack = Math.max(method.maxStack, 5);
    }

    // Makes the static method tell the hook the objects it gets and call the original only if the answer is null. For arguments (object, object, int), no result.
    public static void unlessAnswered(ClassNode node, MethodNode method, MethodInsnNode original) {
        LabelNode answered = new LabelNode();
        InsnList code = method.instructions;
        code.add(call(node, 0, 1));
        code.add(new JumpInsnNode(Opcodes.IFNONNULL, answered));
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new VarInsnNode(Opcodes.ILOAD, 2));
        code.add(new MethodInsnNode(original.getOpcode(), original.owner, original.name, original.desc, original.itf));
        code.add(answered);
        code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        code.add(new InsnNode(Opcodes.RETURN));
        method.maxStack = 5;
        method.maxLocals = 3;
    }

    // The method asks the hook before it takes its object's lock; as it was, it goes on under another name.
    public static void askBeforeLocking(ClassNode node, MethodNode method, String otherName) {
        askBeforeLocking(node, method, otherName, false);
    }

    public static void askBeforeLocking(ClassNode node, MethodNode method, String otherName, boolean orNull) {
        MethodNode asking = new MethodNode(method.access & ~Opcodes.ACC_SYNCHRONIZED, method.name, method.desc, method.signature, null);
        method.name = otherName;
        method.access &= ~(Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED);
        method.access |= Opcodes.ACC_PRIVATE;
        Type[] arguments = Type.getArgumentTypes(method.desc);
        asking.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        for (int i = 0; i < arguments.length; i++) {
            asking.instructions.add(new VarInsnNode(arguments[i].getOpcode(Opcodes.ILOAD), i + 1));
        }
        asking.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, node.name, otherName, method.desc, false));
        asking.instructions.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
        asking.maxLocals = arguments.length + 1;
        asking.maxStack = arguments.length + 1;
        askFirst(node, asking, orNull);
        node.methods.add(asking);
    }
}
