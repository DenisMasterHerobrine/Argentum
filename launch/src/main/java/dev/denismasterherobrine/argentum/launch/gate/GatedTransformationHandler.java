package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService.Phase;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.util.EnumSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.service.modlauncher.MixinTransformationHandler;

public final class GatedTransformationHandler extends MixinTransformationHandler {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String MIXIN_REASON = "mixin";

    private final MixinTargetIndex index;
    private final boolean verify;
    private volatile boolean enabled = true;

    private final boolean pinSession;
    private volatile boolean sessionChecked;

    GatedTransformationHandler(MixinTargetIndex index, boolean verify, boolean pinSession) {
        this.index = index;
        this.verify = verify;
        this.pinSession = pinSession;
        current = this;
    }

    public static boolean heldByCurrentThread() {
        GatedTransformationHandler h = current;
        return h != null && Thread.holdsLock(h);
    }

    private static volatile GatedTransformationHandler current;

    public static boolean knownUntargeted(String className) {
        GatedTransformationHandler h = current;
        if (h == null || !h.enabled) {
            return false;
        }
        try {
            return h.index.isKnownUntargeted(className);
        } catch (Throwable t) {
            return false;
        }
    }

    private record FrameReads(Class<?> transformer, boolean untouched) {}

    private static volatile MethodHandle transformerGetter;
    private volatile FrameReads frameReads;

    public static boolean leavesFrameReads() {
        GatedTransformationHandler h = current;
        return h != null && h.frameReadsUntouched();
    }

    private boolean frameReadsUntouched() {
        try {
            MethodHandle getter = transformerGetter;
            if (getter == null) {
                getter = Internals.lookup().findGetter(MixinTransformationHandler.class, "transformer",
                        Class.forName("org.spongepowered.asm.mixin.transformer.IMixinTransformer", false, MixinTransformationHandler.class.getClassLoader()));
                transformerGetter = getter;
            }
            Object transformer = getter.invoke(this);
            if (transformer == null) {
                return false;
            }
            FrameReads known = frameReads;
            if (known == null || known.transformer() != transformer.getClass()) {
                known = new FrameReads(transformer.getClass(), computesNoFrames(transformer.getClass()));
                frameReads = known;
            }
            return known.untouched();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean computesNoFrames(Class<?> transformer) {
        ClassNode node = new ClassNode();
        try (InputStream in = transformer.getResourceAsStream(transformer.getSimpleName() + ".class")) {
            if (in == null) {
                return false;
            }
            new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (Throwable t) {
            return false;
        }
        for (MethodNode m : node.methods) {
            if (m.name.equals("computeFramesForClass") && m.desc.endsWith(")Z")) {
                int[] expected = {Opcodes.ICONST_0, Opcodes.IRETURN};
                int n = 0;
                for (AbstractInsnNode insn : m.instructions) {
                    if (insn.getOpcode() >= 0 && (n == expected.length || insn.getOpcode() != expected[n++])) {
                        return false;
                    }
                }
                return n == expected.length;
            }
        }
        return false;
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty, String reason) {
        if (!isEmpty && !verify && ITransformerActivity.COMPUTING_FRAMES_REASON.equals(reason) && frameReadsUntouched()
                && super.handlesClass(classType, true, reason) == null) {
            StartupTimeline.MIXIN_SKIPPED.incrementAndGet();
            return null;
        }
        if (isEmpty || !enabled || MIXIN_REASON.equals(reason)) {
            return super.handlesClass(classType, isEmpty, reason);
        }
        boolean skip;
        try {
            skip = index.isKnownUntargeted(classType.getClassName());
        } catch (Throwable t) {
            enabled = false;
            LOG.warn("Argentum mixin gate disabled: target index threw", t);
            return super.handlesClass(classType, isEmpty, reason);
        }
        if (skip && !verify) {
            StartupTimeline.MIXIN_SKIPPED.incrementAndGet();
            return null;
        }
        StartupTimeline.MIXIN_DELEGATED.incrementAndGet();
        return super.handlesClass(classType, isEmpty, reason);
    }

    @Override
    public boolean processClass(Phase phase, ClassNode classNode, Type classType, String reason) {
        if (!sessionChecked && phase != Phase.BEFORE) {
            if (pinSession) {
                MixinSession.pin(this);
            }
            sessionChecked = true;
        }
        boolean check = verify && enabled && !MIXIN_REASON.equals(reason) && phase != Phase.BEFORE;
        String before = check ? shape(classNode) : null;
        long start = System.nanoTime();
        boolean changed = super.processClass(phase, classNode, classType, reason);
        StartupTimeline.MIXIN_NANOS.addAndGet(System.nanoTime() - start);
        if (changed) {
            StartupTimeline.MIXIN_REWRITES.incrementAndGet();
            if (check && !generatesClass(classType)) {
                boolean wouldHaveSkipped;
                try {
                    wouldHaveSkipped = ITransformerActivity.COMPUTING_FRAMES_REASON.equals(reason) && frameReadsUntouched()
                            || index.isKnownUntargeted(classType.getClassName());
                } catch (Throwable t) {
                    wouldHaveSkipped = false;
                }
                if (wouldHaveSkipped) {
                    String after = shape(classNode);
                    if (before.equals(after)) {
                        LOG.warn("VERIFY: Mixin reported {} (reason={}) as transformed, but its shape is unchanged", classType.getClassName(), reason);
                    } else {
                        StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                        LOG.error("VERIFY MISMATCH: mixin gate would have skipped {} (reason={}) but Mixin transformed it:\n  before: {}\n  after:  {}",
                                classType.getClassName(), reason, before, after);
                    }
                }
            }
        }
        return changed;
    }

    private static String shape(ClassNode node) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(node.access).append(' ').append(node.superName).append(' ').append(node.interfaces);
        if (node.fields != null) {
            for (var f : node.fields) {
                sb.append("\n    F:").append(f.access).append(':').append(f.name).append(f.desc);
            }
        }
        if (node.methods != null) {
            for (var m : node.methods) {
                sb.append("\n    M:").append(m.access).append(':').append(m.name).append(m.desc).append('#').append(m.instructions == null ? 0 : m.instructions.size());
                if (m.instructions != null) {
                    java.util.TreeSet<String> calls = new java.util.TreeSet<>();
                    for (var insn : m.instructions) {
                        if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call) {
                            calls.add(call.owner + "." + call.name);
                        } else if (insn instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode indy) {
                            calls.add("indy:" + indy.name + "/" + indy.bsm.getOwner() + "." + indy.bsm.getName());
                        }
                    }
                    sb.append(' ').append(calls);
                }
            }
        }
        sb.append("\n    N:").append(node.nestHostClass).append(node.nestMembers);
        return sb.toString();
    }
}
