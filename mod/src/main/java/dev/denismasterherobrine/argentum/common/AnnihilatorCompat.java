package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

public final class AnnihilatorCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String PACKAGE = "dev.denismasterherobrine.dominionannihilator.";
    private static final String CASTS_FILE = "annihilator-casts.txt";

    private AnnihilatorCompat() {}

    public static boolean applies() {
        return LaunchBridge.feature("mod_runtime_fixes", true) && "1.0.3".equals(OtherMods.version("dominionannihilator"));
    }

    private record Reach(Set<ResourceLocation> ids, Set<String> namespaces, List<Pattern> globs) {
        static final Reach ANYTHING = new Reach(null, null, null);

        boolean excludes(ResourceLocation id) {
            if (this.ids == null || this.ids.contains(id) || this.namespaces.contains(id.getNamespace())) {
                return false;
            }
            if (!this.globs.isEmpty()) {
                String s = id.toString();
                for (Pattern p : this.globs) {
                    if (p.matcher(s).matches()) {
                        return false;
                    }
                }
            }
            return true;
        }
    }

    private record Rules(Object ruleSet, Map<ResourceKey<?>, Reach> reach) {}

    private static volatile Rules rules;
    private static volatile boolean broken;

    public static boolean noRuleMatches(Object ruleSet, ResourceKey<?> registry, ResourceLocation id) {
        if (broken) {
            return false;
        }
        Rules r = rules;
        if (r == null || r.ruleSet() != ruleSet) {
            r = new Rules(ruleSet, new ConcurrentHashMap<>());
            rules = r;
        }
        Reach reach = r.reach().get(registry);
        if (reach == null) {
            try {
                reach = reach(ruleSet, registry);
            } catch (Throwable t) {
                broken = true;
                LOGGER.info("Dominion Annihilator's rules are asked one by one ({})", t.toString());
                return false;
            }
            r.reach().put(registry, reach);
        }
        return reach.excludes(id);
    }

    private static Reach reach(Object ruleSet, ResourceKey<?> registry) throws Throwable {
        MethodHandles.Lookup l = MethodHandles.publicLookup();
        ClassLoader cl = ruleSet.getClass().getClassLoader();
        Class<?> rule = Class.forName(PACKAGE + "config.Rule", false, cl);
        Class<?> link = Class.forName(PACKAGE + "config.Rule$Link", false, cl);
        Class<?> selector = Class.forName(PACKAGE + "config.Selector", false, cl);
        Class<?> exact = Class.forName(PACKAGE + "config.Selector$Exact", false, cl);
        Class<?> tag = Class.forName(PACKAGE + "config.Selector$Tag", false, cl);
        Class<?> namespace = Class.forName(PACKAGE + "config.Selector$Namespace", false, cl);
        Class<?> glob = Class.forName(PACKAGE + "config.Selector$Glob", false, cl);
        MethodHandle ruleRegistry = l.findVirtual(rule, "registry", MethodType.methodType(ResourceKey.class));
        MethodHandle tagRegistry = l.findVirtual(rule, "tagRegistry", MethodType.methodType(ResourceKey.class));
        MethodHandle remove = l.findVirtual(rule, "remove", MethodType.methodType(List.class));
        MethodHandle replaceMap = l.findVirtual(rule, "replaceMap", MethodType.methodType(Map.class));
        MethodHandle ruleLink = l.findVirtual(rule, "link", MethodType.methodType(link));
        MethodHandle exactId = l.findVirtual(exact, "id", MethodType.methodType(ResourceLocation.class));
        MethodHandle tagId = l.findVirtual(tag, "tag", MethodType.methodType(ResourceLocation.class));
        MethodHandle namespaceName = l.findVirtual(namespace, "namespace", MethodType.methodType(String.class));
        MethodHandle globPattern = l.findVirtual(glob, "pattern", MethodType.methodType(Pattern.class));
        MethodHandle members = l.findStatic(Class.forName(PACKAGE + "config.StaticTags", true, cl), "members",
                MethodType.methodType(Set.class, ResourceKey.class, ResourceLocation.class));
        List<?> all = (List<?>) l.findVirtual(ruleSet.getClass(), "all", MethodType.methodType(List.class)).invoke(ruleSet);
        Set<ResourceLocation> ids = new HashSet<>();
        Set<String> namespaces = new HashSet<>();
        List<Pattern> globs = new ArrayList<>();
        for (Object r : all) {
            if (!registry.equals((ResourceKey<?>) ruleRegistry.invoke(r))) {
                continue;
            }
            if (!String.valueOf(ruleLink.invoke(r)).equals("DIRECT") && !String.valueOf(ruleLink.invoke(r)).equals("BLOCK_ITEM")) {
                return Reach.ANYTHING;
            }
            for (Object id : ((Map<?, ?>) replaceMap.invoke(r)).keySet()) {
                ids.add((ResourceLocation) id);
            }
            for (Object s : (List<?>) remove.invoke(r)) {
                if (exact.isInstance(s)) {
                    ids.add((ResourceLocation) exactId.invoke(s));
                } else if (tag.isInstance(s)) {
                    for (Object id : (Set<?>) members.invoke((ResourceKey<?>) tagRegistry.invoke(r), (ResourceLocation) tagId.invoke(s))) {
                        ids.add((ResourceLocation) id);
                    }
                } else if (namespace.isInstance(s)) {
                    namespaces.add((String) namespaceName.invoke(s));
                } else if (glob.isInstance(s)) {
                    globs.add((Pattern) globPattern.invoke(s));
                } else {
                    return Reach.ANYTHING;
                }
            }
        }
        if (!selector.isSealed() || selector.getPermittedSubclasses().length != 4) {
            return Reach.ANYTHING;
        }
        return new Reach(ids, namespaces, globs);
    }

    private static Path castsFile() {
        return FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("compat").resolve(CASTS_FILE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> results() throws ReflectiveOperationException {
        Class<?> scan = Class.forName(PACKAGE + "core.CastScan", true, AnnihilatorCompat.class.getClassLoader());
        return (Map<String, Boolean>) MethodHandles.privateLookupIn(scan, MethodHandles.lookup()).findStaticVarHandle(scan, "RESULTS", Map.class).get();
    }

    public static void startLoadingCasts() {
        if (!applies() || LaunchBridge.feature("verify", false)) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Map<String, Boolean> known = read();
                if (!known.isEmpty()) {
                    Map<String, Boolean> results = results();
                    known.forEach(results::putIfAbsent);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.info("Dominion Annihilator looks for casts as usual ({})", e.toString());
            }
        }, "argentum-annihilator-casts");
        t.setDaemon(true);
        t.start();
    }

    public static void saveCasts() {
        if (!applies()) {
            return;
        }
        try {
            Map<String, Boolean> results = results();
            Map<String, Boolean> known = read();
            if (LaunchBridge.feature("verify", false)) {
                results.forEach((key, value) -> {
                    if (known.containsKey(key) && !known.get(key).equals(value)) {
                        LOGGER.error("VERIFY MISMATCH: Dominion Annihilator's answer for {} was kept as {}", key, known.get(key));
                    }
                });
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Boolean> e : results.entrySet()) {
                String stamp = stamp(e.getKey());
                if (stamp != null) {
                    sb.append(stamp).append('\t').append(e.getValue()).append('\t').append(e.getKey()).append('\n');
                }
            }
            Path file = castsFile();
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(CASTS_FILE + ".tmp");
            Files.writeString(tmp, sb, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            LOGGER.debug("Dominion Annihilator's answers are not kept", e);
        }
    }

    private static Map<String, Boolean> read() {
        Map<String, Boolean> known = new ConcurrentHashMap<>();
        Path file = castsFile();
        if (Files.isRegularFile(file)) {
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String[] parts = line.split("\t", 3);
                    if (parts.length == 3 && parts[0].equals(stamp(parts[2]))) {
                        known.put(parts[2], Boolean.parseBoolean(parts[1]));
                    }
                }
            } catch (IOException e) {
                LOGGER.debug("{} is not readable", file, e);
            }
        }
        return known;
    }

    private static String stamp(String key) {
        int end = key.lastIndexOf(" [");
        if (end <= 0 || !key.substring(0, end).endsWith(".jar")) {
            return null;
        }
        try {
            Path jar = Path.of(key.substring(0, end));
            return jar.isAbsolute() && Files.isRegularFile(jar) ? Files.size(jar) + ":" + Files.getLastModifiedTime(jar).toMillis() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
