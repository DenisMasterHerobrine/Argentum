package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.ISyntheticClassRegistry;
import org.spongepowered.asm.service.modlauncher.MixinTransformationHandler;

public final class MixinSession {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final String ID = "41726765-6e74-4d00-8000-00000a67e9a7";
    private static volatile boolean pinned;

    private MixinSession() {}

    public static boolean pinned() {
        return pinned;
    }

    static void pin(MixinTransformationHandler handler) {
        try {
            MethodHandles.Lookup lookup = Internals.lookup();
            ClassLoader cl = MixinEnvironment.class.getClassLoader();
            Class<?> transformerClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinTransformer", false, cl);
            Class<?> processorClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor", false, cl);
            Class<?> accessorClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinCoprocessorAccessor", false, cl);
            Class<?> coprocessorsClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinCoprocessors", false, cl);
            Field processorId = processorClass.getDeclaredField("sessionId");
            Field accessorId = accessorClass.getDeclaredField("sessionId");
            MethodHandle factoryGetter = lookup.findGetter(MixinTransformationHandler.class, "transformerFactory", IMixinTransformerFactory.class);
            MethodHandle transformerGetter = lookup.findGetter(MixinTransformationHandler.class, "transformer", IMixinTransformer.class);
            MethodHandle transformerSetter = lookup.findSetter(MixinTransformationHandler.class, "transformer", IMixinTransformer.class);
            MethodHandle registrySetter = lookup.findSetter(MixinTransformationHandler.class, "registry", ISyntheticClassRegistry.class);
            MethodHandle processorGetter = lookup.findGetter(transformerClass, "processor", processorClass);
            MethodHandle coprocessorsGetter = lookup.findGetter(processorClass, "coprocessors", coprocessorsClass);
            MethodHandle transformedCount = lookup.findGetter(processorClass, "transformedCount", int.class);
            synchronized (handler) {
                if (pinned) {
                    return;
                }
                IMixinTransformer transformer = (IMixinTransformer) transformerGetter.invoke(handler);
                if (transformer == null) {
                    IMixinTransformerFactory factory = (IMixinTransformerFactory) factoryGetter.invoke(handler);
                    if (factory == null) {
                        return;
                    }
                    transformer = factory.createTransformer();
                    transformerSetter.invoke(handler, transformer);
                    registrySetter.invoke(handler, transformer.getExtensions().getSyntheticClassRegistry());
                }
                if (transformer.getClass() != transformerClass) {
                    LOG.info("Mixin's transformer is a {}; its session id stays random", transformer.getClass().getName());
                    return;
                }
                Object processor = processorGetter.invoke(transformer);
                if ((int) transformedCount.invoke(processor) > 0) {
                    LOG.info("Mixin has processed classes already; its session id stays random");
                    return;
                }
                Object accessor = null;
                for (Object coprocessor : (List<?>) coprocessorsGetter.invoke(processor)) {
                    if (coprocessor.getClass() == accessorClass) {
                        accessor = coprocessor;
                    }
                }
                if (accessor == null) {
                    LOG.info("Mixin's accessor coprocessor not found; its session id stays random");
                    return;
                }
                Internals.setField(accessor, accessorId, ID);
                Internals.setField(processor, processorId, ID);
                pinned = true;
            }
        } catch (Throwable t) {
            LOG.info("Mixin's session id stays random ({})", t.toString());
        }
    }
}
