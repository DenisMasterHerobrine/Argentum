package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.function.Function;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

final class ClassTransformerHook {
    static final String HOOK_NAME = "HOOK";
    private static final String TRANSFORMER = "cpw.mods.modlauncher.ClassTransformer";
    private static final String LOADER = "cpw.mods.modlauncher.TransformingClassLoader";
    private static final String GENERATED = "cpw/mods/modlauncher/ArgentumCachingClassTransformer";
    private static final String DESC = "([BLjava/lang/String;Ljava/lang/String;)[B";

    static volatile MethodHandle original;

    private ClassTransformerHook() {}

    static Object install(ClassLoader loader, Function<Object[], Object> hook) throws Throwable {
        Class<?> loaderClass = loader.getClass();
        if (!loaderClass.getName().equals(LOADER)) {
            throw new IllegalStateException("game class loader is a " + loaderClass.getName());
        }
        MethodHandles.Lookup lookup = Internals.lookup();
        Class<?> transformerClass = Class.forName(TRANSFORMER, false, loaderClass.getClassLoader());
        Field field = loaderClass.getDeclaredField("classTransformer");
        if (field.getType() != transformerClass) {
            throw new IllegalStateException("unexpected classTransformer field " + field);
        }
        Object current = lookup.unreflectGetter(field).invoke(loader);
        if (current == null || current.getClass() != transformerClass) {
            throw new IllegalStateException("class transformer already replaced by " + (current == null ? null : current.getClass().getName()));
        }
        transformerClass.getDeclaredMethod("transform", byte[].class, String.class, String.class);
        Class<?> generated = lookup.in(transformerClass).defineClass(generate());
        Internals.setStatic(generated, HOOK_NAME, Function.class, hook);
        original = lookup.findVirtual(generated, "argentum$original", MethodType.methodType(byte[].class, byte[].class, String.class, String.class));
        Object replacement = Internals.allocateInstance(generated);
        Internals.copyFields(current, replacement, transformerClass, Object.class);
        Internals.setField(loader, field, replacement);
        return replacement;
    }

    private static byte[] generate() {
        String superName = TRANSFORMER.replace('.', '/');
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_FINAL, GENERATED, null, superName, null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, HOOK_NAME, "Ljava/util/function/Function;", null, null).visitEnd();

        MethodVisitor m = cw.visitMethod(0, "transform", DESC, null, null);
        m.visitCode();
        Label viaSuper = new Label();
        m.visitFieldInsn(Opcodes.GETSTATIC, GENERATED, HOOK_NAME, "Ljava/util/function/Function;");
        m.visitVarInsn(Opcodes.ASTORE, 4);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitJumpInsn(Opcodes.IFNULL, viaSuper);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitInsn(Opcodes.ICONST_4);
        m.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
        for (int i = 0; i < 4; i++) {
            m.visitInsn(Opcodes.DUP);
            m.visitIntInsn(Opcodes.BIPUSH, i);
            m.visitVarInsn(Opcodes.ALOAD, i);
            m.visitInsn(Opcodes.AASTORE);
        }
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true);
        m.visitVarInsn(Opcodes.ASTORE, 5);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitJumpInsn(Opcodes.IFNULL, viaSuper);
        m.visitVarInsn(Opcodes.ALOAD, 5);
        m.visitTypeInsn(Opcodes.CHECKCAST, "[B");
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(viaSuper);
        m.visitFrame(Opcodes.F_FULL, 5, new Object[] {GENERATED, "[B", "java/lang/String", "java/lang/String", "java/util/function/Function"}, 0, new Object[0]);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "transform", DESC, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        MethodVisitor o = cw.visitMethod(Opcodes.ACC_PUBLIC, "argentum$original", DESC, null, null);
        o.visitCode();
        o.visitVarInsn(Opcodes.ALOAD, 0);
        o.visitVarInsn(Opcodes.ALOAD, 1);
        o.visitVarInsn(Opcodes.ALOAD, 2);
        o.visitVarInsn(Opcodes.ALOAD, 3);
        o.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "transform", DESC, false);
        o.visitInsn(Opcodes.ARETURN);
        o.visitMaxs(0, 0);
        o.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
