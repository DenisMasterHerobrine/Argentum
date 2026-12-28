package dev.denismasterherobrine.argentum.launch.cache;

import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import dev.denismasterherobrine.argentum.launch.Internals;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class Jasione {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    private static final String PLUGIN = "me.decce.jasione.service.forgelike.LaunchPluginServiceImpl";
    private static final String HOLDERS = "me/decce/jasione/cached/";

    private final Object plugin;
    private final MethodHandle findModule, addReads, gameLoader, classExists, generateFor, defineClass;
    private final Set<String> defined = ConcurrentHashMap.newKeySet();
    private final Set<Module> reading = ConcurrentHashMap.newKeySet();

    private Jasione(Object plugin, MethodHandle findModule, MethodHandle addReads, MethodHandle gameLoader, MethodHandle classExists,
                    MethodHandle generateFor, MethodHandle defineClass) {
        this.plugin = plugin;
        this.findModule = findModule;
        this.addReads = addReads;
        this.gameLoader = gameLoader;
        this.classExists = classExists;
        this.generateFor = generateFor;
        this.defineClass = defineClass;
    }

    static Jasione find(ILaunchPluginService plugin) {
        if (!plugin.getClass().getName().equals(PLUGIN)) {
            return null;
        }
        try {
            MethodHandles.Lookup l = Internals.lookup();
            ClassLoader cl = plugin.getClass().getClassLoader();
            String pkg = "me.decce.jasione.service.transform.";
            Class<?> reflection = Class.forName(pkg + "ReflectionUtil", true, cl);
            Class<?> constants = Class.forName(pkg + "TransformationConstants", true, cl);
            Class<?> generator = Class.forName(pkg + "CacheClassGenerator", true, cl);
            Class<?> core = Class.forName("me.decce.jasione.core.Jasione", true, cl);
            Class<?> configClass = Class.forName("me.decce.jasione.core.JasioneConfig", true, cl);
            Object config = l.findStatic(core, "getConfig", MethodType.methodType(configClass)).invoke();
            if ((boolean) l.findGetter(configClass, "printOptimization", boolean.class).invoke(config)
                    || (boolean) l.findGetter(configClass, "dumpClasses", boolean.class).invoke(config)) {
                return null;
            }
            String cacheName = (String) l.findStatic(constants, "cacheClassName", MethodType.methodType(String.class, String.class)).invoke("a/B");
            if (!cacheName.equals(HOLDERS + "a/B")) {
                return null;
            }
            return new Jasione(plugin,
                    l.findVirtual(plugin.getClass(), "findModule", MethodType.methodType(Module.class, String.class)),
                    l.findStatic(reflection, "addReadsAllUnnamed", MethodType.methodType(void.class, Module.class)),
                    l.findStatic(constants, "findClassLoaderForCacheClass", MethodType.methodType(ClassLoader.class)),
                    l.findStatic(reflection, "classExists", MethodType.methodType(boolean.class, ClassLoader.class, String.class)),
                    l.findStatic(generator, "generateFor", MethodType.methodType(byte[].class, String.class, int.class)),
                    l.findStatic(reflection, "defineClass", MethodType.methodType(Class.class, ClassLoader.class, String.class, byte[].class)));
        } catch (Throwable t) {
            LOG.info("Jasione is not the expected shape ({}); classes it changes are not kept", t.toString());
            return null;
        }
    }

    static List<String> enums(byte[] out) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return null;
        }
        List<String> enums = new ArrayList<>(2);
        for (String r : refs) {
            if (r.startsWith(HOLDERS)) {
                enums.add(r.substring(HOLDERS.length()));
            }
        }
        return enums;
    }

    void replay(String className, byte[] out, List<String> enums) throws Throwable {
        ClassLoader loader = null;
        for (String e : enums) {
            if (defined.contains(e)) {
                continue;
            }
            if (loader == null) {
                loader = (ClassLoader) gameLoader.invoke();
            }
            String holder = (HOLDERS + e).replace('/', '.');
            if (!(boolean) classExists.invoke(loader, holder)) {
                int version = (out[4] & 0xFF) << 24 | (out[5] & 0xFF) << 16 | (out[6] & 0xFF) << 8 | out[7] & 0xFF;
                byte[] bytes = (byte[]) generateFor.invoke(e, version);
                try {
                    Class<?> ignored = (Class<?>) defineClass.invoke(loader, holder, bytes);
                } catch (LinkageError alreadyDefined) {
                    // another thread was faster
                }
            }
            defined.add(e);
        }
        Module module = (Module) findModule.invoke(plugin, className);
        if (module != null && reading.add(module)) {
            addReads.invoke(module);
        }
    }
}
