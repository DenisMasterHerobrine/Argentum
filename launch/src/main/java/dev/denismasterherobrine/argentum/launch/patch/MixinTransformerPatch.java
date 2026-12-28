package dev.denismasterherobrine.argentum.launch.patch;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.function.Function;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;

// Mixin's own transformer leaves a class no mixin targets at once: without its global lock, and whatever other mods have put around it.
public final class MixinTransformerPatch {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/patch");
    private static final String TRANSFORMER = "org.spongepowered.asm.mixin.transformer.MixinTransformer";
    private static final String ENVIRONMENT = "Lorg/spongepowered/asm/mixin/MixinEnvironment;";

    // Class name -> whether Mixin itself wants the class, null if not known.
    private static volatile Function<String, Boolean> claims;
    private static volatile boolean applied;

    public interface Original {
        byte[] transform(byte[] input);
    }

    public interface BytesHook {
        // input: null for a class the loader has not found. The answer is null for Mixin's own way, NO_CLASS if there is no such class.
        byte[] transform(Object transformer, String className, byte[] input, Original original);
    }

    public static final byte[] NO_CLASS = {};
    private static final Function<Object, Object> HOOK = new Function<>() {
        @Override
        public Object apply(Object args) {
            return answer((Object[]) args);
        }
    };
    private static final String BYTES = "argentum$transformClassBytes";
    private static final String BYTES_DESC = "(Ljava/lang/String;Ljava/lang/String;[B)[B";
    private static volatile BytesHook bytesHook;
    private static MethodHandle ownBytes;

    private MixinTransformerPatch() {}

    public static void apply() {
        if (!LaunchConfig.get().feature("mixin_gate")) {
            return;
        }
        try {
            applied = Hooks.define(Mixins.class, TRANSFORMER, MixinTransformerPatch::patch, HOOK, LOG, "entry");
            if (applied) {
                LOG.info("Patched Mixin's entry (classes no mixin targets pass without its lock)");
            }
        } catch (Throwable t) {
            LOG.info("Could not patch Mixin's entry; it stays as is ({})", t.toString());
        }
    }

    public static boolean applied() {
        return applied;
    }

    public static void claims(Function<String, Boolean> answers) {
        claims = answers;
    }

    // For loaders that hand over bytes. False if this Mixin has no such entry.
    public static boolean bytes(BytesHook hook) {
        try {
            Class<?> transformer = Class.forName(TRANSFORMER, false, Mixins.class.getClassLoader());
            ownBytes = Internals.lookup().findVirtual(transformer, BYTES, MethodType.methodType(byte[].class, String.class, String.class, byte[].class))
                    .asType(MethodType.methodType(byte[].class, Object.class, String.class, String.class, byte[].class));
            bytesHook = hook;
            return true;
        } catch (ReflectiveOperationException e) {
            LOG.info("Mixin takes classes in an unknown way; its entry for bytes stays as is ({})", e.toString());
            return false;
        }
    }

    private static byte[] own(Object transformer, String name, byte[] input) {
        try {
            return (byte[]) ownBytes.invokeExact(transformer, name, name, input);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    // {transformer, environment, class name} for the question, with the class as well for the work; {transformer, name, name, bytes} for bytes.
    private static Object answer(Object[] args) {
        if (args.length == 4 && (args[3] == null || args[3] instanceof byte[])) {
            BytesHook hook = bytesHook;
            if (hook == null || args[2] == null) {
                return null;
            }
            String name = (String) args[2];
            byte[] answer = hook.transform(args[0], name, (byte[]) args[3], input -> own(args[0], name, input));
            // Hooks.askFirst: the hook itself stands for null.
            return answer == NO_CLASS ? HOOK : answer;
        }
        Function<String, Boolean> known = claims;
        Boolean wanted = known == null || args[2] == null ? null : known.apply((String) args[2]);
        return args.length == 3 || Boolean.FALSE.equals(wanted) ? wanted : null;
    }

    private static byte[] patch(byte[] original) {
        ClassNode node = Hooks.read(original);
        MethodNode question = Hooks.method(node, "couldTransformClass", "(" + ENVIRONMENT + "Ljava/lang/String;)Z");
        MethodNode work = Hooks.method(node, "transformClass", "(" + ENVIRONMENT + "Ljava/lang/String;Lorg/objectweb/asm/tree/ClassNode;)Z");
        if (work == null) {
            return null;
        }
        // The question is not there in every version.
        if (question != null) {
            Hooks.askBeforeLocking(node, question, "argentum$couldTransformClass");
        }
        Hooks.askBeforeLocking(node, work, "argentum$transformClass");
        if (LoaderBackend.get().mixinGetsBytes()) {
            MethodNode bytes = Hooks.method(node, "transformClassBytes", BYTES_DESC);
            if (bytes != null) {
                Hooks.askBeforeLocking(node, bytes, BYTES, true);
            }
        }
        return Hooks.write(node);
    }
}
