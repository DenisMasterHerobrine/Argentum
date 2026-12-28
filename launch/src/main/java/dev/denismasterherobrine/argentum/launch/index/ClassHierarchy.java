package dev.denismasterherobrine.argentum.launch.index;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

public final class ClassHierarchy {
    private static final String[] NONE = new String[0];
    private static final Map<String, String[]> SUPERTYPES = new ConcurrentHashMap<>(1 << 17);
    private static final LongAdder FINGERPRINT = new LongAdder();

    private ClassHierarchy() {}

    public static void add(String internalName, String superName, Set<String> interfaces) {
        String[] supers;
        if (superName == null && interfaces.isEmpty()) {
            supers = NONE;
        } else {
            supers = new String[(superName == null ? 0 : 1) + interfaces.size()];
            int i = 0;
            if (superName != null) {
                supers[i++] = superName;
            }
            for (String itf : interfaces) {
                supers[i++] = itf;
            }
        }
        String[] before = SUPERTYPES.put(internalName, supers);
        FINGERPRINT.add(hash(internalName, supers) - (before == null ? 0 : hash(internalName, before)));
    }

    private static long hash(String internalName, String[] supers) {
        long h = mix(0x2545F4914F6CDD1DL, internalName);
        for (String s : supers) {
            h = mix(h, s);
        }
        return h;
    }

    private static long mix(long h, String s) {
        long a = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) {
            a = 31 * a + s.charAt(i);
        }
        h ^= a + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h * 0xBF58476D1CE4E5B9L;
    }

    public static long fingerprint() {
        return FINGERPRINT.sum();
    }

    public static String[] supertypes(String internalName) {
        return SUPERTYPES.get(internalName);
    }

    public static String[] supertypesOrEmpty(String internalName) {
        String[] s = SUPERTYPES.get(internalName);
        return s == null ? NONE : s;
    }

    private static volatile Set<String> gamePackages;

    // The packages (with dots) of the game and the mods. A class of any other cannot implement an interface of theirs.
    public static void gamePackages(Set<String> packages) {
        gamePackages = packages;
    }

    private static boolean belowGame(String internalName) {
        Set<String> packages = gamePackages;
        int slash = internalName.lastIndexOf('/');
        return packages != null && slash > 0 && !packages.contains(internalName.substring(0, slash).replace('/', '.'));
    }

    // Whether a class is, or has above it, the given one; also true if a class on the way up is not known. For classes of libraries as well.
    public static boolean mayExtend(String internalName, String target) {
        String name = internalName;
        for (int i = 0; i < 256; i++) {
            if (name.equals(target)) {
                return true;
            }
            if (isJdk(name)) {
                return false;
            }
            String[] supers = SUPERTYPES.get(name);
            if (supers == null || supers.length == 0) {
                return true;
            }
            // The first one is the class above, the others are interfaces.
            name = supers[0];
        }
        return true;
    }

    // targets: interfaces of the game or of mods, not of the libraries below them.
    public static boolean mayImplement(String internalName, Set<String> targets) {
        ArrayDeque<String> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        queue.add(internalName);
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) {
                continue;
            }
            if (targets.contains(name)) {
                return true;
            }
            String[] supers = SUPERTYPES.get(name);
            if (supers == null) {
                if (isJdk(name) || belowGame(name)) {
                    continue;
                }
                return true;
            }
            for (String s : supers) {
                queue.add(s);
            }
        }
        return false;
    }

    private static boolean isJdk(String internalName) {
        return internalName.startsWith("java/") || internalName.startsWith("javax/") || internalName.startsWith("jdk/") || internalName.startsWith("sun/");
    }
}
