package dev.denismasterherobrine.argentum.launch.layer;

import cpw.mods.cl.JarModuleFinder;
import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.Environment;
import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.ModuleLayerHandler;
import cpw.mods.modlauncher.TransformStore;
import cpw.mods.modlauncher.TransformingClassLoader;
import cpw.mods.modlauncher.api.IModuleLayerManager.Layer;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.lang.module.ResolutionException;
import java.lang.module.ResolvedModule;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GameLayerBuilder {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/layer");
    private static final String HANDLER = "cpw.mods.modlauncher.TransformationServicesHandler";
    private static final String GENERATED = "cpw/mods/modlauncher/ArgentumTransformationServicesHandler";

    private static volatile Handles handles;

    private record Handles(MethodHandle layersGetter, MethodHandle completedGetter, MethodHandle pathOrJarBuild,
                           MethodHandle layerInfoNew, MethodHandle layerInfoLayer, MethodHandle layerInfoCl,
                           MethodHandle transformStoreGetter) {}

    private GameLayerBuilder() {}

    public static void install() {
        if (!LaunchConfig.get().feature("fast_module_resolution")) {
            return;
        }
        try {
            if (!Internals.available()) {
                throw new IllegalStateException("loader internals unavailable", Internals.initFailure());
            }
            FastResolver.probe();
            MethodHandles.Lookup lookup = Internals.lookup();
            Class<?> handlerClass = Class.forName(HANDLER, false, Launcher.class.getClassLoader());
            java.lang.reflect.Field launcherField = Launcher.class.getDeclaredField("transformationServicesHandler");
            if (launcherField.getType() != handlerClass) {
                throw new IllegalStateException("unexpected Launcher.transformationServicesHandler type " + launcherField.getType());
            }
            Object current = lookup.unreflectGetter(launcherField).invoke(Launcher.INSTANCE);
            if (current.getClass() != handlerClass) {
                LOG.info("ModLauncher's transformation services handler is already replaced ({}); fast module resolution disabled", current.getClass().getName());
                return;
            }
            handles = probeHandles(lookup, handlerClass);
            Class<?> generated = lookup.in(handlerClass).defineClass(generateSubclass());
            Internals.setStatic(generated, "HOOK", Function.class, (Function<Object[], Object>) GameLayerBuilder::build);
            Object replacement = lookup.findConstructor(generated, MethodType.methodType(void.class, TransformStore.class, ModuleLayerHandler.class))
                    .invoke((TransformStore) handles.transformStoreGetter().invoke(current), (ModuleLayerHandler) null);
            Internals.copyFields(current, replacement, handlerClass, Object.class);
            Internals.setField(Launcher.INSTANCE, launcherField, replacement);
            LOG.info("Installed fast module resolution for the GAME layer");
        } catch (Throwable t) {
            LOG.warn("Fast module resolution unavailable (ModLauncher or JDK internals do not match expectations); the JDK resolver is used", t);
        }
    }

    private static Handles probeHandles(MethodHandles.Lookup lookup, Class<?> handlerClass) throws ReflectiveOperationException {
        Class<?> pathOrJar = Class.forName("cpw.mods.modlauncher.ModuleLayerHandler$PathOrJar", false, ModuleLayerHandler.class.getClassLoader());
        Class<?> layerInfo = Class.forName("cpw.mods.modlauncher.ModuleLayerHandler$LayerInfo", false, ModuleLayerHandler.class.getClassLoader());
        return new Handles(
                lookup.findGetter(ModuleLayerHandler.class, "layers", EnumMap.class),
                lookup.findGetter(ModuleLayerHandler.class, "completedLayers", EnumMap.class),
                lookup.findVirtual(pathOrJar, "build", MethodType.methodType(SecureJar.class)),
                lookup.findConstructor(layerInfo, MethodType.methodType(void.class, ModuleLayer.class, ModuleClassLoader.class)),
                lookup.findVirtual(layerInfo, "layer", MethodType.methodType(ModuleLayer.class)),
                lookup.findVirtual(layerInfo, "cl", MethodType.methodType(ModuleClassLoader.class)),
                lookup.findGetter(handlerClass, "transformStore", TransformStore.class));
    }

    private static Object build(Object[] args) {
        Handles h = handles;
        Configuration cf;
        List<SecureJar> jars;
        Map<Layer, Object> completed;
        try {
            ModuleLayerHandler layerHandler = (ModuleLayerHandler) args[3];
            @SuppressWarnings("unchecked")
            Map<Layer, List<?>> layers = (Map<Layer, List<?>>) h.layersGetter().invoke(layerHandler);
            @SuppressWarnings("unchecked")
            Map<Layer, Object> completedLayers = (Map<Layer, Object>) h.completedGetter().invoke(layerHandler);
            completed = completedLayers;
            jars = new ArrayList<>();
            for (Object pathOrJar : layers.getOrDefault(Layer.GAME, List.of())) {
                jars.add((SecureJar) h.pathOrJarBuild().invoke(pathOrJar));
            }
            List<String> targets = jars.stream().map(SecureJar::name).toList();
            List<Configuration> parentConfigs = new ArrayList<>();
            for (Layer parent : Layer.GAME.getParent()) {
                parentConfigs.add(((ModuleLayer) h.layerInfoLayer().invoke(completed.get(parent))).configuration());
            }
            ModuleFinder finder = JarModuleFinder.of(jars.toArray(SecureJar[]::new));
            long start = System.nanoTime();
            cf = FastResolver.resolve(finder, parentConfigs, targets);
            if (cf == null) {
                StartupTimeline.mark("layer.game.resolve: not applicable, JDK resolver used");
                LOG.info("Fast module resolution does not apply to this GAME layer; using the JDK resolver");
                try {
                    cf = Configuration.resolveAndBind(finder, parentConfigs, ModuleFinder.of(), targets);
                } catch (ResolutionException e) {
                    LOG.error("Error while resolving modules.", e);
                    throw e;
                }
            } else {
                StartupTimeline.mark(String.format("layer.game.resolve (fast, %d modules, %.0f ms)", targets.size(), (System.nanoTime() - start) / 1e6));
                if (LaunchConfig.get().verify) {
                    verify(cf, Configuration.resolveAndBind(finder, parentConfigs, ModuleFinder.of(), targets));
                }
            }
        } catch (ResolutionException e) {
            throw e;
        } catch (Throwable t) {
            LOG.warn("Fast GAME layer resolution failed; ModLauncher builds the layer itself", t);
            return null;
        }
        try {
            List<ModuleLayer> directParents = new ArrayList<>();
            for (Layer parent : Layer.GAME.getParent()) {
                directParents.add((ModuleLayer) h.layerInfoLayer().invoke(completed.get(parent)));
            }
            List<ModuleLayer> allParents = directParents.stream().<ModuleLayer>mapMulti((layer, out) -> {
                out.accept(layer);
                layer.parents().forEach(out);
            }).toList();
            TransformingClassLoader classLoader = new TransformingClassLoader(
                    (TransformStore) h.transformStoreGetter().invoke(args[0]), (LaunchPluginHandler) args[1], (Environment) args[2], cf, allParents);
            ModuleLayer.Controller controller = ModuleLayer.defineModules(cf, directParents, f -> classLoader);
            completed.put(Layer.GAME, h.layerInfoNew().invoke(controller.layer(), classLoader));
            classLoader.setFallbackClassLoader((ModuleClassLoader) h.layerInfoCl().invoke(completed.get(Layer.BOOT)));
            ((ModuleClassLoader) h.layerInfoCl().invoke(completed.get(Layer.PLUGIN))).setFallbackClassLoader(classLoader);
            return classLoader;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Could not define the GAME module layer", t);
        }
    }

    private static void verify(Configuration fast, Configuration jdk) {
        Map<String, Set<String>> a = readsByName(fast);
        Map<String, Set<String>> b = readsByName(jdk);
        if (a.equals(b)) {
            LOG.info("VERIFY: fast module resolution matches the JDK resolver ({} modules)", a.size());
            return;
        }
        StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
        for (String name : new TreeSet<>(b.keySet())) {
            if (!b.get(name).equals(a.get(name))) {
                Set<String> missing = new TreeSet<>(b.get(name));
                if (a.get(name) != null) missing.removeAll(a.get(name));
                Set<String> extra = a.get(name) == null ? Set.of() : new TreeSet<>(a.get(name));
                extra.removeAll(b.get(name));
                LOG.error("VERIFY MISMATCH: module {} reads differ (missing {}, extra {})", name, missing, extra);
            }
        }
        if (!a.keySet().equals(b.keySet())) {
            LOG.error("VERIFY MISMATCH: module sets differ: fast {} / jdk {}", a.keySet(), b.keySet());
        }
    }

    private static Map<String, Set<String>> readsByName(Configuration cf) {
        Map<String, Set<String>> out = new TreeMap<>();
        for (ResolvedModule m : cf.modules()) {
            out.put(m.name(), m.reads().stream().map(r -> r.name() + "@" + System.identityHashCode(r.configuration())).collect(Collectors.toCollection(TreeSet::new)));
        }
        int fastId = cf.modules().isEmpty() ? 0 : System.identityHashCode(cf);
        Map<String, Set<String>> normalized = new TreeMap<>();
        out.forEach((k, v) -> normalized.put(k, v.stream().map(s -> s.endsWith("@" + fastId) ? s.substring(0, s.lastIndexOf('@')) + "@self" : s)
                .collect(Collectors.toCollection(TreeSet::new))));
        return normalized;
    }

    private static byte[] generateSubclass() {
        String superName = HANDLER.replace('.', '/');
        String desc = "(Lcpw/mods/modlauncher/LaunchPluginHandler;Lcpw/mods/modlauncher/Environment;Lcpw/mods/modlauncher/ModuleLayerHandler;)Lcpw/mods/modlauncher/TransformingClassLoader;";
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_SUPER | Opcodes.ACC_FINAL, GENERATED, null, superName, null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "HOOK", "Ljava/util/function/Function;", null, null).visitEnd();

        MethodVisitor init = cw.visitMethod(0, "<init>", "(Lcpw/mods/modlauncher/TransformStore;Lcpw/mods/modlauncher/ModuleLayerHandler;)V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 1);
        init.visitVarInsn(Opcodes.ALOAD, 2);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "(Lcpw/mods/modlauncher/TransformStore;Lcpw/mods/modlauncher/ModuleLayerHandler;)V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();

        MethodVisitor m = cw.visitMethod(0, "buildTransformingClassLoader", desc, null, null);
        m.visitCode();
        m.visitFieldInsn(Opcodes.GETSTATIC, GENERATED, "HOOK", "Ljava/util/function/Function;");
        m.visitInsn(Opcodes.ICONST_4);
        m.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
        for (int i = 0; i < 4; i++) {
            m.visitInsn(Opcodes.DUP);
            m.visitIntInsn(Opcodes.BIPUSH, i);
            m.visitVarInsn(Opcodes.ALOAD, i);
            m.visitInsn(Opcodes.AASTORE);
        }
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true);
        m.visitVarInsn(Opcodes.ASTORE, 4);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        Label fallback = new Label();
        m.visitJumpInsn(Opcodes.IFNULL, fallback);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitTypeInsn(Opcodes.CHECKCAST, "cpw/mods/modlauncher/TransformingClassLoader");
        m.visitInsn(Opcodes.ARETURN);
        m.visitLabel(fallback);
        m.visitFrame(Opcodes.F_FULL, 5, new Object[] {GENERATED, "cpw/mods/modlauncher/LaunchPluginHandler", "cpw/mods/modlauncher/Environment",
                "cpw/mods/modlauncher/ModuleLayerHandler", "java/lang/Object"}, 0, new Object[0]);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitVarInsn(Opcodes.ALOAD, 3);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "buildTransformingClassLoader", desc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }
}
