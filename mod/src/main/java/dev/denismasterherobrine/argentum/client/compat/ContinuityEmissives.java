package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

public final class ContinuityEmissives {
    private static final int FEW = 4000;
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final ThreadLocal<Set<ResourceLocation>> ABSENT = new ThreadLocal<>();

    private record Handles(ThreadLocal<?> context, MethodHandle suffix) {}

    private static volatile Handles handles;
    private static volatile boolean broken;

    private ContinuityEmissives() {}

    public static void askAhead(ResourceManager manager, Map<ResourceLocation, ?> sprites) {
        if (broken || sprites.size() < FEW || Boolean.getBoolean("argentum.test.noEmissives")) {
            return;
        }
        try {
            Handles h = handles();
            String suffix = h.context().get() == null ? null : (String) h.suffix().invoke();
            if (suffix == null) {
                return;
            }
            long start = System.nanoTime();
            Set<ResourceLocation> absent = ConcurrentHashMap.newKeySet(sprites.size() * 2);
            List<ResourceLocation> ids = new ArrayList<>(sprites.keySet());
            ParallelWork.pool().submit(() -> ids.parallelStream().forEach(id -> {
                if (!id.getPath().endsWith(suffix)) {
                    try {
                        ResourceLocation emissive = id.withPath(id.getPath() + suffix);
                        if (!sprites.containsKey(emissive)) {
                            ResourceLocation file = emissive.withPath("textures/" + emissive.getPath() + ".png");
                            if (manager.getResource(file).isEmpty()) {
                                absent.add(file);
                            }
                        }
                    } catch (RuntimeException e) {
                        // Continuity asks itself
                    }
                }
            })).join();
            ABSENT.set(absent);
            ACTIVE.incrementAndGet();
            LaunchBridge.mark(String.format(java.util.Locale.ROOT, "compat.continuity.emissive_sprites asked on all cores (%d sprites, %d without, %d ms)",
                    ids.size(), absent.size(), (System.nanoTime() - start) / 1_000_000L));
        } catch (Throwable t) {
            broken = true;
            LogUtils.getLogger().info("Continuity asks for emissive sprites one by one ({})", t.toString());
        }
    }

    public static void end() {
        if (ACTIVE.get() > 0 && ABSENT.get() != null) {
            ABSENT.remove();
            ACTIVE.decrementAndGet();
        }
    }

    public static boolean absent(ResourceLocation file) {
        if (ACTIVE.get() == 0) {
            return false;
        }
        Set<ResourceLocation> absent = ABSENT.get();
        return absent != null && absent.contains(file);
    }

    private static Handles handles() throws ReflectiveOperationException {
        Handles h = handles;
        if (h == null) {
            ClassLoader cl = ContinuityEmissives.class.getClassLoader();
            Class<?> context = Class.forName("me.pepperbell.continuity.client.resource.AtlasLoaderLoadContext", true, cl);
            Class<?> loader = Class.forName("me.pepperbell.continuity.client.resource.EmissiveSuffixLoader", true, cl);
            h = new Handles((ThreadLocal<?>) context.getField("THREAD_LOCAL").get(null),
                    MethodHandles.publicLookup().findStatic(loader, "getEmissiveSuffix", MethodType.methodType(String.class)));
            handles = h;
        }
        return h;
    }
}
