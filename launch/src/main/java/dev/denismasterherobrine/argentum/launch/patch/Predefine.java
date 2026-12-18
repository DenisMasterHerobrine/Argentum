package dev.denismasterherobrine.argentum.launch.patch;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import dev.denismasterherobrine.argentum.launch.Internals;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;

final class Predefine {
    private Predefine() {}

    static boolean define(ClassLoader loader, Module module, String target, String anchorName, UnaryOperator<byte[]> patcher, Logger log, String what)
            throws Throwable {
        MethodHandles.Lookup trusted = Internals.lookup();
        MethodHandle findLoaded = trusted.findVirtual(ClassLoader.class, "findLoadedClass", MethodType.methodType(Class.class, String.class));
        if ((Class<?>) findLoaded.invoke(loader, target) != null) {
            log.info("{} is already loaded; its {} stays unpatched", target, what);
            return false;
        }
        byte[] original;
        try (InputStream in = module.getResourceAsStream(target.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new IllegalStateException("cannot read " + target);
            }
            original = in.readAllBytes();
        }
        byte[] patched = patcher.apply(original);
        if (patched == null) {
            log.info("{} does not have the expected shape; left unpatched", target);
            return false;
        }
        Class<?> anchor = Class.forName(anchorName, false, loader);
        Object lock = trusted.findVirtual(ClassLoader.class, "getClassLoadingLock", MethodType.methodType(Object.class, String.class)).invoke(loader, target);
        synchronized (lock) {
            if ((Class<?>) findLoaded.invoke(loader, target) != null) {
                log.info("{} is already loaded; its {} stays unpatched", target, what);
                return false;
            }
            // Not Lookup.defineClass: it links the class, which loads others.
            MethodHandle define = trusted.findVirtual(ClassLoader.class, "defineClass", MethodType.methodType(Class.class, String.class, byte[].class,
                    int.class, int.class, java.security.ProtectionDomain.class));
            Class<?> ignored = (Class<?>) define.invoke(loader, target, patched, 0, patched.length, anchor.getProtectionDomain());
        }
        return true;
    }

    static Module serviceModule(String packageName) {
        ModuleLayer layer = Launcher.INSTANCE.findLayerManager().flatMap(m -> m.getLayer(IModuleLayerManager.Layer.SERVICE)).orElse(null);
        if (layer == null) {
            return null;
        }
        for (Module m : layer.modules()) {
            if (m.getPackages().contains(packageName)) {
                return m;
            }
        }
        return null;
    }

    static void makeReadable(Module from) throws Throwable {
        Module to = Predefine.class.getModule();
        if (from.isNamed() && !from.canRead(to)) {
            Internals.lookup().findVirtual(Module.class, "implAddReads", MethodType.methodType(void.class, Module.class)).invoke(from, to);
        }
    }
}
