package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.jarhandling.SecureJar;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.discovery.EarlyJars;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.platform.MainAttributes;

public final class MixinContainers {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");
    private static final Map<Path, CompletableFuture<Object>> AHEAD = new ConcurrentHashMap<>();
    private static volatile Handles handles;
    private static volatile boolean broken;

    private record Handles(Map<URI, Object> instances, MethodHandle ofUri, MethodHandle empty, MethodHandle attributes, Class<?> unionFs,
                           MethodHandle basePaths) {}

    private MixinContainers() {}

    private static Handles handles() {
        LaunchConfig config = LaunchConfig.get();
        if (broken || config.disabled || !config.feature("parallel_mod_metadata")) {
            return null;
        }
        Handles h = handles;
        if (h == null) {
            synchronized (MixinContainers.class) {
                h = handles;
                if (h == null && !broken) {
                    try {
                        MethodHandles.Lookup l = Internals.lookup();
                        @SuppressWarnings("unchecked")
                        Map<URI, Object> instances = (Map<URI, Object>) l.findStaticGetter(MainAttributes.class, "instances", Map.class).invoke();
                        Class<?> unionFs = Class.forName("cpw.mods.niofs.union.UnionFileSystem", false, SecureJar.class.getClassLoader());
                        h = new Handles(instances,
                                l.findConstructor(MainAttributes.class, MethodType.methodType(void.class, URI.class)),
                                l.findConstructor(MainAttributes.class, MethodType.methodType(void.class)),
                                l.findGetter(MainAttributes.class, "attributes", Attributes.class),
                                unionFs, l.findVirtual(unionFs, "getBasePaths", MethodType.methodType(List.class)));
                        handles = h;
                    } catch (Throwable t) {
                        broken = true;
                        LOG.info("Mixin reads the jar manifests itself ({})", t.toString());
                    }
                }
            }
        }
        return h;
    }

    public static void prepare(Path jar) {
        Handles h = handles();
        if (h == null) {
            return;
        }
        CompletableFuture<Object> future = new CompletableFuture<>();
        if (AHEAD.putIfAbsent(jar, future) == null) {
            Object attributes = null;
            try {
                attributes = h.ofUri().invoke(jar.toUri());
            } catch (Throwable t) {
                // Mixin reads it itself
            } finally {
                future.complete(attributes);
            }
        }
    }

    static void fill(List<?> resources) {
        Handles h = handles();
        if (h == null) {
            AHEAD.clear();
            return;
        }
        try {
            Map<URI, CompletableFuture<Object>> results = new LinkedHashMap<>();
            for (Object resource : resources) {
                if (!(resource instanceof SecureJar jar)) {
                    continue;
                }
                Path path = jar.getPrimaryPath();
                URI uri = path.toUri();
                if (h.instances().containsKey(uri) || results.containsKey(uri)) {
                    continue;
                }
                if (path.getFileSystem() != FileSystems.getDefault()) {
                    Manifest manifest = nested(h, jar, path) ? jar.moduleDataProvider().getManifest() : null;
                    if (manifest != null) {
                        Object attributes = h.empty().invoke();
                        ((Attributes) h.attributes().invoke(attributes)).putAll(manifest.getMainAttributes());
                        results.put(uri, CompletableFuture.completedFuture(attributes));
                    }
                    continue;
                }
                CompletableFuture<Object> ahead = AHEAD.remove(path);
                results.put(uri, ahead != null ? ahead : CompletableFuture.supplyAsync(() -> {
                    try {
                        return h.ofUri().invoke(uri);
                    } catch (Throwable t) {
                        return null;
                    }
                }, EarlyJars.pool()));
            }
            List<URI> uris = new ArrayList<>(results.keySet());
            for (URI uri : uris) {
                Object attributes = results.get(uri).join();
                if (attributes != null) {
                    h.instances().putIfAbsent(uri, attributes);
                }
            }
        } catch (Throwable t) {
            LOG.debug("Mixin reads the jar manifests itself", t);
        } finally {
            AHEAD.clear();
        }
    }

    private static boolean nested(Handles h, SecureJar jar, Path path) throws Throwable {
        if (!"jij".equals(path.getFileSystem().provider().getScheme()) || !path.equals(path.getRoot())) {
            return false;
        }
        Object fs = jar.getRootPath().getFileSystem();
        return h.unionFs().isInstance(fs) && ((List<?>) h.basePaths().invoke(fs)).equals(List.of(path));
    }
}
