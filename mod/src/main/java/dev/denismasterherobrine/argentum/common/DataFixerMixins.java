package dev.denismasterherobrine.argentum.common;

import dev.denismasterherobrine.argentum.LaunchBridge;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import org.objectweb.asm.ClassReader;

// What other mods' mixins change in the classes that run while the data fixers are built.
final class DataFixerMixins {
    // Schemas and fixes extend classes of this library. Their own names cannot be used: on Fabric the game's classes have others at runtime.
    private static final String LIBRARY = "com/mojang/datafixers/";
    // Those of the library that call the game's. Its types know nothing of the game.
    private static final Set<String> CALLERS = Set.of(LIBRARY + "schemas/Schema", LIBRARY + "DataFix", LIBRARY + "DataFixerBuilder");
    // Fabric API's, in nearly every game on Fabric: lets a schema keep dimensions it does not know, and uses nothing else of the game.
    private static final Set<String> HARMLESS = Set.of("fabric-dimensions-v1.mixins.json");
    private static final int MAX_DEPTH = 64;

    private DataFixerMixins() {}

    // The first one found, or why that is not known; null if there is none.
    static String first() {
        Set<String> own = Set.of(internal(DataFixers.class.getName()), internal(References.class.getName()));
        for (Map.Entry<String, Set<String>> config : LaunchBridge.mixinTargets().entrySet()) {
            if (config.getKey().startsWith("unknown")) {
                return config.getKey();
            }
            if (HARMLESS.contains(config.getKey())) {
                continue;
            }
            for (String target : config.getValue()) {
                String name = internal(target);
                if (own.contains(name) || CALLERS.contains(name) || !name.startsWith(LIBRARY) && extendsLibrary(name)) {
                    return config.getKey() + " changes " + target;
                }
            }
        }
        return null;
    }

    private static String internal(String name) {
        return name.replace('.', '/');
    }

    private static boolean extendsLibrary(String internalName) {
        String name = internalName;
        for (int i = 0; name != null && i < MAX_DEPTH; i++) {
            if (name.startsWith(LIBRARY)) {
                return true;
            }
            name = name.startsWith("java/") ? null : above(name);
        }
        return false;
    }

    // Null if the class is not there: mixins for mods that are not installed name such classes.
    private static String above(String internalName) {
        String known = LaunchBridge.classAbove(internalName);
        if (known != null) {
            return known;
        }
        try (InputStream in = DataFixerMixins.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
            return in == null ? null : new ClassReader(in.readAllBytes()).getSuperName();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
