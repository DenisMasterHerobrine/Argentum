package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class Silicium {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    private static final String TRANSFORMER = "dev.denismasterherobrine.silicium.coremod.SiliciumTransformer";
    private final Class<?> transformerClass;
    private final Map<String, Integer> classes;
    private final MethodHandle transformed;
    private final MethodHandle lambdasRewritten;
    final long fingerprint;

    private Silicium(Class<?> transformerClass, Map<String, Integer> classes, MethodHandle transformed, MethodHandle lambdasRewritten, long fingerprint) {
        this.transformerClass = transformerClass;
        this.classes = classes;
        this.transformed = transformed;
        this.lambdasRewritten = lambdasRewritten;
        this.fingerprint = fingerprint;
    }

    static Silicium find(Map<String, List<Object>> transformers) {
        for (List<Object> list : transformers.values()) {
            for (Object t : list) {
                if (t.getClass().getName().equals(TRANSFORMER)) {
                    try {
                        MethodHandles.Lookup l = Internals.lookup();
                        @SuppressWarnings("unchecked")
                        Map<String, Integer> classes = (Map<String, Integer>) l.findGetter(t.getClass(), "classes", Map.class).invoke(t);
                        Class<?> state = Class.forName("dev.denismasterherobrine.silicium.coremod.CoremodState", false, t.getClass().getClassLoader());
                        MethodHandle transformed = l.findStatic(state, "transformed", MethodType.methodType(void.class, String.class));
                        MethodHandle lambdas = l.findStatic(state, "lambdasRewritten", MethodType.methodType(void.class, int.class));
                        long fp = ClassBytes.mix(Fingerprints.codeSource(t.getClass()), Fingerprints.configFiles("silicium"));
                        return new Silicium(t.getClass(), classes, transformed, lambdas, fp);
                    } catch (Throwable e) {
                        LOG.info("Silicium's coremod is not the expected shape ({}); classes it changes are not kept", e.toString());
                        return null;
                    }
                }
            }
        }
        return null;
    }

    boolean is(Object transformer) {
        return transformer.getClass() == transformerClass;
    }

    int flags(String internal) {
        Integer f = classes.get(internal);
        return f == null ? 0 : f;
    }

    // These lambdas are hot in shape merging; the JIT cannot inline Silicium's version.
    static final String HOT_LAMBDA_CLASS = "net/minecraft/world/phys/shapes/BooleanOp";

    static byte[] restoreHotLambdas(byte[] out) {
        ClassReader reader = new ClassReader(out);
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(reader, 0);
        int[] changed = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override
                    public void visitInvokeDynamicInsn(String iName, String iDesc, Handle bsm, Object... bsmArgs) {
                        if (bsm.getOwner().equals("dev/denismasterherobrine/silicium/lambda/LazyLambdas") && bsm.getName().equals("metafactory")
                                && bsm.getDesc().equals(JDK_METAFACTORY.getDesc())) {
                            bsm = JDK_METAFACTORY;
                            changed[0]++;
                        }
                        super.visitInvokeDynamicInsn(iName, iDesc, bsm, bsmArgs);
                    }
                };
            }
        }, 0);
        return changed[0] == 0 ? out : writer.toByteArray();
    }

    private static final Handle JDK_METAFACTORY = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);

    byte[] replayData(byte[] out) {
        int[] counts = new int[2];
        new ClassReader(out).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                        if (opcode == Opcodes.INVOKESTATIC && (owner.equals("dev/denismasterherobrine/silicium/texture/ImageEviction") && mName.equals("pixels")
                                || owner.equals("dev/denismasterherobrine/silicium/vertex/QuadVertices") && mName.equals("vertices"))) {
                            counts[0]++;
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String iName, String iDesc, Handle bsm, Object... bsmArgs) {
                        if (bsm.getOwner().equals("dev/denismasterherobrine/silicium/lambda/LazyLambdas")) {
                            counts[1]++;
                        }
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        return new byte[] {(byte) (counts[0] > 0 ? 1 : 0), (byte) (counts[1] >>> 24), (byte) (counts[1] >>> 16), (byte) (counts[1] >>> 8), (byte) counts[1]};
    }

    void replay(String internal, byte[] data) throws Throwable {
        if (data == null || data.length < 5) {
            return;
        }
        if (data[0] != 0) {
            transformed.invoke(internal);
        }
        int lambdas = ((data[1] & 0xFF) << 24) | ((data[2] & 0xFF) << 16) | ((data[3] & 0xFF) << 8) | (data[4] & 0xFF);
        if (lambdas > 0) {
            lambdasRewritten.invoke(lambdas);
        }
    }
}
