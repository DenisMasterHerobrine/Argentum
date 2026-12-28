package dev.denismasterherobrine.argentum.launch.loader;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.util.Map;
import java.util.function.Predicate;

public final class ModuleLoaders {
    private ModuleLoaders() {}

    // For the ModuleClassLoader of SecureJarHandler and of FML 10 and later.
    public static Predicate<String> belowGame(ClassLoader loader) throws Throwable {
        Class<?> type = loader.getClass();
        while (!type.getSimpleName().equals("ModuleClassLoader")) {
            type = type.getSuperclass();
        }
        Map<?, ?> packageLoaders = (Map<?, ?>) Internals.lookup().findGetter(type, "parentLoaders", Map.class).invoke(loader);
        Map<?, ?> ownPackages = (Map<?, ?>) Internals.lookup().findGetter(type, "packageLookup", Map.class).invoke(loader);
        return name -> {
            int dot = name.lastIndexOf('.');
            if (dot < 0) {
                return true;
            }
            String pkg = name.substring(0, dot);
            Object owner = packageLoaders.get(pkg);
            return owner == null ? !ownPackages.containsKey(pkg) : owner != loader;
        };
    }
}
