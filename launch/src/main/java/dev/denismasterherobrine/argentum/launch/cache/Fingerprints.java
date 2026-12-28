package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import dev.denismasterherobrine.argentum.launch.scan.JarStamp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Fingerprints {
    private static final Map<Object, Long> CACHE = new ConcurrentHashMap<>();

    private Fingerprints() {}

    private static final Map<String, Long> PACKAGE_MODULES = new java.util.concurrent.ConcurrentHashMap<>();

    static long packageModule(String internalPackage) {
        return PACKAGE_MODULES.computeIfAbsent(internalPackage, pkg -> {
            String dotted = pkg.replace('/', '.');
            try {
                for (ModuleLayer layer : LoaderBackend.get().layers()) {
                    for (Module m : layer.modules()) {
                        if (m.getPackages().contains(dotted)) {
                            return module(m, dotted);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // unknown
            }
            return 0L;
        });
    }

    private static long module(Module module, String fallbackName) throws Exception {
        var layer = module.getLayer();
        if (layer != null && module.getName() != null) {
            var resolved = layer.configuration().findModule(module.getName());
            if (resolved.isPresent() && resolved.get().reference().location().isPresent()) {
                var uri = resolved.get().reference().location().get();
                String nested = nestedJar(uri);
                if (nested != null) {
                    String version = module.getDescriptor().rawVersion().orElse(null);
                    return ClassBytes.mixStrong(5, module.getName() + "@"
                            + (version != null ? version : nested.substring(nested.lastIndexOf('/') + 1)));
                }
                Path p = "file".equals(uri.getScheme()) ? Path.of(uri) : jarOnDisk(uri);
                if (p == null) {
                    return 0L;
                }
                long h = ClassBytes.mixStrong(3, JarStamp.stablePath(p));
                if (Files.isRegularFile(p)) {
                    h = ClassBytes.mix(ClassBytes.mix(h, Files.size(p)), JarStamp.of(p,
                            Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class)));
                }
                return h;
            }
        }
        return 0L;
    }

    public static long codeSource(Class<?> c) {
        return CACHE.computeIfAbsent(c, k -> {
            try {
                Path p = null;
                var module = c.getModule();
                var layer = module.getLayer();
                if (layer != null && module.getName() != null) {
                    var resolved = layer.configuration().findModule(module.getName());
                    if (resolved.isPresent() && resolved.get().reference().location().isPresent()) {
                        var uri = resolved.get().reference().location().get();
                        String nested = nestedJar(uri);
                        if (nested != null) {
                            // Nested jar: which copy FML picks varies between launches, so not keyed by location.
                            String version = module.getDescriptor().rawVersion().orElse(null);
                            return ClassBytes.mixStrong(5, module.getName() + "@"
                                    + (version != null ? version : nested.substring(nested.lastIndexOf('/') + 1)));
                        }
                        if ("file".equals(uri.getScheme())) {
                            p = Path.of(uri);
                        } else {
                            p = jarOnDisk(uri);
                            if (p == null) {
                                return ClassBytes.mixStrong(1, uri.toString());
                            }
                        }
                    }
                }
                if (p == null && c.getProtectionDomain().getCodeSource() != null && c.getProtectionDomain().getCodeSource().getLocation() != null) {
                    p = Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI());
                }
                if (p == null) {
                    return ClassBytes.mixStrong(2, c.getName());
                }
                long h = ClassBytes.mixStrong(3, JarStamp.stablePath(p));
                if (Files.isRegularFile(p)) {
                    h = ClassBytes.mix(ClassBytes.mix(h, Files.size(p)), JarStamp.of(p,
                            Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class)));
                }
                return h;
            } catch (Throwable t) {
                return ClassBytes.mixStrong(4, c.getName());
            }
        });
    }

    private static String nestedJar(java.net.URI uri) {
        if (!"union".equals(uri.getScheme()) || uri.getPath() == null) {
            return null;
        }
        String key = uri.getPath();
        int bang = key.indexOf('!');
        if (bang >= 0) {
            key = key.substring(0, bang);
        }
        key = key.replaceAll("#\\d+", "");
        int inner = key.toLowerCase(java.util.Locale.ROOT).lastIndexOf(".jar/");
        return inner < 0 ? null : key.substring(inner + 5);
    }

    private static Path jarOnDisk(java.net.URI uri) {
        if (!"union".equals(uri.getScheme())) {
            return null;
        }
        String path = uri.getPath();
        if (path == null) {
            return null;
        }
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        int bang = path.indexOf('!');
        if (bang >= 0) {
            path = path.substring(0, bang);
        }
        if (path.length() > 2 && path.charAt(0) == '/' && path.charAt(2) == ':') {
            path = path.substring(1);
        }
        try {
            Path p = Path.of(path);
            return Files.exists(p) ? p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static long configFiles(String prefix) {
        long h = ClassBytes.mixStrong(5, prefix);
        try {
            Path dir = LoaderBackend.get().configDir();
            if (dir == null || !Files.isDirectory(dir)) {
                return h;
            }
            List<Path> files = new ArrayList<>();
            try (var ds = Files.newDirectoryStream(dir, prefix + "*")) {
                for (Path p : ds) {
                    if (Files.isRegularFile(p)) {
                        files.add(p);
                    }
                }
            }
            files.sort(null);
            for (Path p : files) {
                h = ClassBytes.mix(ClassBytes.mixStrong(h, p.getFileName().toString()), ClassBytes.hash(Files.readAllBytes(p)));
            }
        } catch (Throwable ignored) {
            // the jar identity still covers the code
        }
        return h;
    }
}
