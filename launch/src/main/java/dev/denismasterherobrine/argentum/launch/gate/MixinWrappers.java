package dev.denismasterherobrine.argentum.launch.gate;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

// Mods put transformers of their own around Mixin's. Mixin's is found inside any of them; what the wrapper itself does with a class is only known for LibJF's.
public final class MixinWrappers {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final Set<String> LIBJF = Set.of("io.gitlab.jfronny.libjf.unsafe.asm.", "dev.jfronny.libjf.unsafe.asm.");
    private static final String TRANSFORMER = "AsmTransformer";
    private static final String INTERFACE_PATCH = "patch.targeting.InterfaceImplTargetPatch";

    // stock: Mixin's own, null if not found. interfaces: whose implementations the wrapper changes itself; null if it may change any class.
    private record Known(Object wrapper, Set<?> configs, int size, Object stock, Set<String> interfaces, String found) {}

    private static final AtomicReference<Known> KNOWN = new AtomicReference<>();

    private MixinWrappers() {}

    public static boolean isStock(Object transformer) {
        return transformer.getClass().getName().equals("org.spongepowered.asm.mixin.transformer.MixinTransformer")
                && transformer.getClass().getClassLoader() == MixinEnvironment.class.getClassLoader();
    }

    // Mixin's own transformer, also from inside a wrapper that is understood; otherwise the given one.
    public static Object unwrapped(Object transformer) {
        if (transformer == null || isStock(transformer)) {
            return transformer;
        }
        Known k = inspected(transformer);
        return k.stock() == null ? transformer : k.stock();
    }

    // Empty for Mixin's own transformer, null for a wrapper that is not understood.
    public static Set<String> interfaces(Object transformer) {
        return transformer == null || isStock(transformer) ? Set.of() : inspected(transformer).interfaces();
    }

    // Not one thread at a time: looking into a wrapper loads classes, and a thread that asks here may be loading one of them.
    private static Known inspected(Object transformer) {
        Known k = KNOWN.get();
        if (k == null || k.wrapper() != transformer || k.configs() != null && k.configs().size() != k.size()) {
            Known now = inspect(transformer);
            if (KNOWN.compareAndSet(k, now)) {
                LOG.info(now.found());
            }
            return now;
        }
        return k;
    }

    private static Known inspect(Object wrapper) {
        Object stock = null;
        try {
            stock = stockInside(wrapper, 0);
        } catch (Throwable t) {
            LOG.info("Could not look into the transformer around Mixin's: {}", t.toString());
        }
        Known unknown = new Known(wrapper, null, 0, stock, null, "Mixin's transformer is wrapped by " + wrapper.getClass().getName()
                + ", which may change any class: it is asked for each one" + (stock == null ? "; Mixin's own was not found inside" : ""));
        try {
            return stock == null ? unknown : libjf(wrapper, stock, unknown);
        } catch (Throwable t) {
            LOG.info("Could not inspect the transformer around Mixin's: {}", t.toString());
            return unknown;
        }
    }

    private static Object stockInside(Object wrapper, int depth) throws Throwable {
        for (Class<?> c = wrapper.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()) {
                    Object value = Internals.lookup().unreflectGetter(field).invoke(wrapper);
                    if (value instanceof IMixinTransformer inner && value != wrapper) {
                        Object stock = isStock(inner) ? inner : depth < 3 ? stockInside(inner, depth + 1) : null;
                        if (stock != null) {
                            return stock;
                        }
                    }
                }
            }
        }
        return null;
    }

    // LibJF's patches implementations of a few interfaces and leaves all other classes to Mixin; unknown if it does more.
    private static Known libjf(Object wrapper, Object stock, Known unknown) throws Throwable {
        Class<?> c = wrapper.getClass();
        String libjf = c.getPackageName() + ".";
        if (!LIBJF.contains(libjf) || !c.getName().equals(libjf + TRANSFORMER) || !LaunchConfig.get().feature("libjf_supertype_index")) {
            return unknown;
        }
        MethodHandles.Lookup lookup = Internals.lookup();
        Set<?> configs = (Set<?>) lookup.findGetter(c, "asmConfigs", Set.class).invoke(wrapper);
        int size = configs.size();
        Set<String> interfaces = new HashSet<>();
        for (Object config : configs) {
            Set<?> patches = (Set<?>) lookup.findVirtual(config.getClass(), "getPatches", MethodType.methodType(Set.class)).invoke(config);
            for (Object patch : patches) {
                String itf = patch.getClass().getName().equals(libjf + INTERFACE_PATCH)
                        ? (String) lookup.findGetter(patch.getClass(), "targetInterface", String.class).invoke(patch) : null;
                if (itf == null) {
                    return unknown;
                }
                interfaces.add(itf.replace('.', '/'));
            }
        }
        return new Known(wrapper, configs, size, stock, Set.copyOf(interfaces),
                "Mixin's transformer is wrapped by LibJF; its patches target implementations of " + interfaces + ", which the mixin gate always passes on");
    }
}
