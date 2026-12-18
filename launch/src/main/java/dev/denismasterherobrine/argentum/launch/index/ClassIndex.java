package dev.denismasterherobrine.argentum.launch.index;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class ClassIndex {
    private static final Map<String, Set<String>> DIST_BY_PACKAGE = new ConcurrentHashMap<>(4096);

    private ClassIndex() {}

    public static Boolean needsDistCleaning(String internalName) {
        int slash = internalName.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        Set<String> needing = DIST_BY_PACKAGE.get(internalName.substring(0, slash));
        if (needing == null) {
            return null;
        }
        return needing.contains(internalName);
    }

    public static void addPackage(String internalPackage, Set<String> classesNeedingDistCleaning) {
        if (internalPackage.isEmpty()) {
            return;
        }
        Set<String> value = classesNeedingDistCleaning.isEmpty() ? Collections.emptySet() : Set.copyOf(classesNeedingDistCleaning);
        DIST_BY_PACKAGE.merge(internalPackage, value, (a, b) -> {
            if (a.isEmpty()) return b;
            if (b.isEmpty()) return a;
            Set<String> merged = new HashSet<>(a);
            merged.addAll(b);
            return Set.copyOf(merged);
        });
    }

    public static int indexedPackages() {
        return DIST_BY_PACKAGE.size();
    }

    private static final Map<String, Long> JAR_BY_PACKAGE = new ConcurrentHashMap<>(4096);

    public static void addPackageJar(String internalPackage, long jarIdentity) {
        if (!internalPackage.isEmpty() && jarIdentity != 0) {
            JAR_BY_PACKAGE.put(internalPackage, jarIdentity);
        }
    }

    private static final java.util.Set<Long> JARS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void addJar(long jarIdentity) {
        if (jarIdentity != 0) {
            JARS.add(jarIdentity);
        }
    }

    public static long allJarsFingerprint() {
        long[] ids = JARS.stream().mapToLong(Long::longValue).sorted().toArray();
        long h = 0;
        for (long id : ids) {
            h = (h ^ id) * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L;
        }
        return h;
    }

    public static long packageJar(String internalPackage) {
        Long id = JAR_BY_PACKAGE.get(internalPackage);
        return id == null ? 0 : id;
    }
}
