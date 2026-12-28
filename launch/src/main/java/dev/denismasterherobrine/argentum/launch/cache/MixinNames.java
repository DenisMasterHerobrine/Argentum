package dev.denismasterherobrine.argentum.launch.cache;

import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class MixinNames {
    private static final Pattern HANDLER = Pattern.compile("^(handler|redirect|modify|localvar|constant|wrapOperation|wrapWithCondition|modifyExpressionValue|modifyReturnValue|modifyReceiver|wrapMethod|args)\\$[a-z]{3}\\d{3}\\$");
    // Ends in a number that goes on counting when a class is made a second time.
    private static final Pattern UNIQUE = Pattern.compile("^(md|fd)[0-9a-f]{6}\\$(.*?)(\\$[0-9a-f]+)?$");
    private static final Pattern GENERIC = Pattern.compile("\\$[a-z]{3}\\d{3}\\$");
    private static final Pattern PRESERVED = Pattern.compile("_\\$(md|fd)\\$[0-9a-f]{6}\\$");

    private MixinNames() {}

    static boolean equivalent(byte[] a, byte[] b) {
        return shape(a).equals(shape(b));
    }

    static String firstDifference(byte[] a, byte[] b) {
        try {
            String[] x = shape(a).split("\n");
            String[] y = shape(b).split("\n");
            for (int i = 0; i < Math.max(x.length, y.length); i++) {
                String l = i < x.length ? x[i] : "<none>";
                String r = i < y.length ? y[i] : "<none>";
                if (!l.equals(r)) {
                    return "cached: " + abbreviate(l) + " | fresh: " + abbreviate(r);
                }
            }
            return "shapes equal (bytes differ)";
        } catch (RuntimeException e) {
            return "unreadable: " + e;
        }
    }

    private static String abbreviate(String s) {
        return s.length() <= 400 ? s : s.substring(0, 400) + "...";
    }

    private static String norm(String name) {
        String n = HANDLER.matcher(name).replaceFirst("$1\\$ID\\$");
        n = UNIQUE.matcher(n).replaceFirst("$1ID\\$$2");
        n = PRESERVED.matcher(n).replaceAll("_\\$$1\\$ID\\$");
        return GENERIC.matcher(n).replaceAll("\\$ID\\$");
    }

    private static String shape(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        StringBuilder sb = new StringBuilder(4096);
        sb.append(node.access).append(' ').append(node.name).append(' ').append(node.superName).append(' ').append(node.interfaces).append('\n');
        java.util.List<String> fields = new java.util.ArrayList<>();
        for (FieldNode f : node.fields) {
            fields.add(f.access + " " + norm(f.name) + " " + f.desc);
        }
        java.util.Collections.sort(fields);
        sb.append(fields).append('\n');
        java.util.List<String> methods = new java.util.ArrayList<>();
        for (MethodNode m : node.methods) {
            StringBuilder ms = new StringBuilder();
            ms.append(m.access).append(' ').append(norm(m.name)).append(m.desc).append(" {");
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() < 0) {
                    continue;
                }
                ms.append(insn.getOpcode());
                if (insn instanceof MethodInsnNode call) {
                    ms.append(':').append(call.owner).append('.').append(norm(call.name)).append(call.desc);
                } else if (insn instanceof FieldInsnNode field) {
                    ms.append(':').append(field.owner).append('.').append(norm(field.name));
                } else if (insn instanceof InvokeDynamicInsnNode indy) {
                    ms.append(':').append(indy.bsm.getOwner()).append('.').append(indy.bsm.getName());
                }
                ms.append(',');
            }
            ms.append('}');
            if (m.visibleAnnotations != null) {
                for (AnnotationNode an : m.visibleAnnotations) {
                    ms.append(" @").append(an.desc);
                }
            }
            methods.add(ms.toString());
        }
        java.util.Collections.sort(methods);
        for (String m : methods) {
            sb.append(m).append('\n');
        }
        return sb.toString();
    }
}
