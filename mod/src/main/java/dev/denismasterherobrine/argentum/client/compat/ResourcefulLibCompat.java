package dev.denismasterherobrine.argentum.client.compat;

import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;

public final class ResourcefulLibCompat {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static volatile MethodHandle statesCodec;
    private static volatile boolean broken;
    private static volatile Map<JsonElement, DataResult<?>> decoded;

    private ResourcefulLibCompat() {}

    public static void begin(Map<ResourceLocation, JsonElement> files) {
        decoded = null;
        if (broken) {
            return;
        }
        try {
            if (statesCodec == null) {
                Class<?> states = Class.forName("com.teamresourceful.resourcefullib.client.highlights.state.HighlightStates", false,
                        ResourcefulLibCompat.class.getClassLoader());
                statesCodec = MethodHandles.lookup().findStatic(states, "codec", MethodType.methodType(Codec.class, Block.class));
            }
        } catch (ReflectiveOperationException e) {
            broken = true;
            LOGGER.warn("Resourceful Lib's highlight API does not match; highlights are decoded sequentially", e);
            return;
        }
        List<Map.Entry<ResourceLocation, JsonElement>> entries = new ArrayList<>(files.entrySet());
        DataResult<?>[] results = new DataResult<?>[entries.size()];
        List<Integer> indices = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            indices.add(i);
        }
        long start = System.nanoTime();
        ParallelWork.runCollectingFailures(indices, i -> {
            Map.Entry<ResourceLocation, JsonElement> entry = entries.get(i);
            Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(entry.getKey());
            if (block.isPresent()) {
                try {
                    Codec<?> codec = (Codec<?>) statesCodec.invokeExact(block.get());
                    results[i] = codec.parse(JsonOps.INSTANCE, entry.getValue());
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new IllegalStateException(t);
                }
            }
        }, "Resourceful Lib highlight decode");
        Map<JsonElement, DataResult<?>> map = new IdentityHashMap<>(entries.size() * 2);
        for (int i = 0; i < results.length; i++) {
            if (results[i] != null) {
                map.put(entries.get(i).getValue(), results[i]);
            }
        }
        decoded = map;
        LaunchBridge.mark(String.format("compat.resourcefullib.highlights (%d files, %d ms)", entries.size(), (System.nanoTime() - start) / 1_000_000L));
    }

    public static DataResult<?> decoded(Object ops, Object json) {
        Map<JsonElement, DataResult<?>> map = decoded;
        return map != null && ops == JsonOps.INSTANCE ? map.get(json) : null;
    }

    public static void end() {
        decoded = null;
        int mismatches = MISMATCHES.getAndSet(0);
        int checked = CHECKED.getAndSet(0);
        if (checked > 0) {
            LaunchBridge.mark("verify.resourcefullib.highlights (" + checked + " files, " + mismatches + " mismatches)");
        }
    }

    private static final AtomicInteger CHECKED = new AtomicInteger();
    private static final AtomicInteger MISMATCHES = new AtomicInteger();

    public static void verify(Object json, DataResult<?> parallel, DataResult<?> sequential) {
        CHECKED.incrementAndGet();
        if (!parallel.result().equals(sequential.result())) {
            if (MISMATCHES.incrementAndGet() <= 10) {
                LOGGER.error("VERIFY MISMATCH: Resourceful Lib highlight {}: parallel {} sequential {}", json, parallel, sequential);
            }
        }
    }
}
