package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.io.Reader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class ScriptCoremods {
    private static final List<String> REACHES_OUT = List.of("Packages.", "getSystemPropertyFlag", "isClassLoaded", "loadFile", "loadData",
            "Math.random", "Date(", "Date.now", "load(", "eval(");
    private static final java.util.regex.Pattern JAVA_TYPE = java.util.regex.Pattern.compile("Java\\.type\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)");
    private static final Map<Object, Long> KEYS = new ConcurrentHashMap<>();
    private static volatile MethodHandle coreModGetter;
    private static volatile MethodHandle coreNameGetter;

    private ScriptCoremods() {}

    private static String root(Class<?> type) {
        return type.getName().startsWith("net.minecraftforge.") ? "net.minecraftforge.coremod" : "net.neoforged.coremod";
    }

    static long key(Object transformer) {
        try {
            if (coreModGetter == null) {
                String root = root(transformer.getClass());
                Class<?> base = Class.forName(root + ".transformer.CoreModBaseTransformer", false, transformer.getClass().getClassLoader());
                Class<?> coreModClass = Class.forName(root + ".CoreMod", false, transformer.getClass().getClassLoader());
                coreModGetter = Internals.lookup().findGetter(base, "coreMod", coreModClass).asType(MethodType.methodType(Object.class, Object.class));
                coreNameGetter = Internals.lookup().findGetter(base, "coreName", String.class).asType(MethodType.methodType(String.class, Object.class));
            }
            Object coreMod = coreModGetter.invoke(transformer);
            String coreName = (String) coreNameGetter.invoke(transformer);
            long script = KEYS.computeIfAbsent(coreMod, ScriptCoremods::scriptKey);
            return script == 0 ? 0 : ClassBytes.mixStrong(script, String.valueOf(coreName));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long scriptKey(Object coreMod) {
        try {
            ClassLoader cl = coreMod.getClass().getClassLoader();
            boolean forge = root(coreMod.getClass()).startsWith("net.minecraftforge.");
            Class<?> source = Class.forName(forge ? "net.minecraftforge.forgespi.coremod.ICoreModFile" : "net.neoforged.coremod.ICoreModScriptSource", false, cl);
            var lookup = Internals.lookup();
            Object file = lookup.findVirtual(coreMod.getClass(), "getFile", MethodType.methodType(source)).invoke(coreMod);
            String text;
            try (Reader reader = (Reader) lookup.findVirtual(source, "readCoreMod", MethodType.methodType(Reader.class)).invoke(file)) {
                text = new String(readAll(reader));
            }
            Object owner = lookup.findVirtual(source, "getOwnerId", MethodType.methodType(String.class)).invoke(file);
            // Forge's own only reach into Forge's jar, whose version is part of every key.
            boolean own = forge && "forge".equals(owner);
            for (String s : REACHES_OUT) {
                if (!own && text.contains(s)) {
                    return 0;
                }
            }
            var types = JAVA_TYPE.matcher(text);
            while (types.find()) {
                String type = types.group(1);
                if (!type.startsWith("org.objectweb.asm.") && !type.equals("net.neoforged.coremod.api.ASMAPI") && !type.equals("net.minecraftforge.coremod.api.ASMAPI")) {
                    return 0;
                }
            }
            if (JAVA_TYPE.matcher(text).replaceAll("").contains("java.")) {
                return 0;
            }
            long k = ClassBytes.hash(text.getBytes(StandardCharsets.UTF_8));
            return ClassBytes.mixStrong(k == 0 ? 1 : k, String.valueOf(owner));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static char[] readAll(Reader reader) throws java.io.IOException {
        StringBuilder sb = new StringBuilder(4096);
        char[] buf = new char[4096];
        int n;
        while ((n = reader.read(buf)) > 0) {
            sb.append(buf, 0, n);
        }
        char[] out = new char[sb.length()];
        sb.getChars(0, sb.length(), out, 0);
        return out;
    }
}
