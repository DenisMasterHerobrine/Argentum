package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ForkJoinTask;
import java.util.function.BiConsumer;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

public final class LanguageFiles {
    private static final int MIN_FILES = 32;

    private record Parsed(List<String> keys, List<String> values, List<String> componentKeys, List<Component> components, Throwable failure) {}

    private static final class Session {
        final Map<ResourceLocation, List<Resource>> stacks = new HashMap<>();
        final Map<Resource, ForkJoinTask<Parsed>> files = new IdentityHashMap<>();
        final long start = System.nanoTime();
    }

    private static final ThreadLocal<Session> SESSION = new ThreadLocal<>();

    private LanguageFiles() {}

    public static void begin(ResourceManager manager, List<String> languages) {
        SESSION.remove();
        if (!LaunchBridge.feature("parallel_language_files", true) || parserChanged()) {
            return;
        }
        Session s = new Session();
        for (String language : languages) {
            String path = String.format(Locale.ROOT, "lang/%s.json", language);
            for (String namespace : manager.getNamespaces()) {
                try {
                    ResourceLocation location = /*? if >=1.21 {*/ ResourceLocation.fromNamespaceAndPath(namespace, path) /*?} else {*/ /*new ResourceLocation(namespace, path) *//*?}*/;
                    List<Resource> stack = manager.getResourceStack(location);
                    s.stacks.put(location, stack);
                    for (Resource resource : stack) {
                        s.files.put(resource, null);
                    }
                } catch (Exception e) {
                    // the game meets it again, and reports it
                }
            }
        }
        if (s.files.size() < MIN_FILES) {
            return;
        }
        s.files.replaceAll((resource, none) -> ParallelWork.pool().submit(() -> parse(resource)));
        SESSION.set(s);
    }

    // A mod that patches the parser may keep state in it (owo-lib does, in static fields): its files are parsed one after another then.
    private static boolean parserChanged() {
        for (Method method : Language.class.getDeclaredMethods()) {
            MixinMerged merged = method.getAnnotation(MixinMerged.class);
            if (merged != null && !merged.mixin().startsWith("dev.denismasterherobrine.argentum.")) {
                LogUtils.getLogger().info("Language files are parsed one after another: {} changes how they are read", merged.mixin());
                return true;
            }
        }
        return false;
    }

    public static void end() {
        Session s = SESSION.get();
        SESSION.remove();
        if (s != null && s.files.size() > 200) {
            LaunchBridge.mark("language.files on all cores (" + s.files.size() + " files, " + (System.nanoTime() - s.start) / 1_000_000L + " ms)");
        }
    }

    private static Parsed parse(Resource resource) {
        Parsed p = new Parsed(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null);
        try (InputStream in = resource.open()) {
            Language.loadFromJson(in, (key, value) -> {
                p.keys().add(key);
                p.values().add(value);
            //? if neoforge {
            }, (key, component) -> {
                p.componentKeys().add(key);
                p.components().add(component);
            //?}
            });
            return p;
        } catch (Exception e) {
            return new Parsed(p.keys(), p.values(), p.componentKeys(), p.components(), e);
        }
    }

    public static List<Resource> stack(ResourceLocation location) {
        Session s = SESSION.get();
        return s == null ? null : s.stacks.get(location);
    }

    public static boolean ahead(Resource resource) {
        Session s = SESSION.get();
        return s != null && s.files.containsKey(resource);
    }

    public static boolean replay(Resource resource, BiConsumer<String, String> strings, BiConsumer<String, Component> components) {
        Session s = SESSION.get();
        ForkJoinTask<Parsed> task = s == null ? null : s.files.get(resource);
        if (task == null) {
            return false;
        }
        Parsed p = task.join();
        if (LaunchBridge.feature("verify", false)) {
            verify(resource, p);
        }
        for (int i = 0; i < p.keys().size(); i++) {
            strings.accept(p.keys().get(i), p.values().get(i));
        }
        for (int i = 0; i < p.components().size(); i++) {
            components.accept(p.componentKeys().get(i), p.components().get(i));
        }
        if (p.failure() != null) {
            throw LanguageFiles.<RuntimeException>unchecked(p.failure());
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException unchecked(Throwable t) throws T {
        throw (T) t;
    }

    private static void verify(Resource resource, Parsed p) {
        Parsed again = parse(resource);
        if (!again.keys().equals(p.keys()) || !again.values().equals(p.values()) || !again.componentKeys().equals(p.componentKeys())
                || !again.components().equals(p.components()) || (again.failure() == null) != (p.failure() == null)) {
            LogUtils.getLogger().error("VERIFY MISMATCH: a language file of {} was parsed differently on another thread", resource.sourcePackId());
        }
    }
}
