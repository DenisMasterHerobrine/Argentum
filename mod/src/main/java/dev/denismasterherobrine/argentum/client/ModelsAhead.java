package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;

public final class ModelsAhead {
    private static final long PATIENCE_SECONDS = 10;
    private static volatile Map<ResourceLocation, ForkJoinTask<BlockModel>> tasks;
    private static final AtomicInteger TAKEN = new AtomicInteger();
    private static long started;

    private ModelsAhead() {}

    public static void start(Map<ResourceLocation, BlockModel> files, Collection<ModelResourceLocation> models) {
        if (!LaunchBridge.feature("parallel_model_parsing", true) || models.size() < 64) {
            return;
        }
        started = System.nanoTime();
        TAKEN.set(0);
        Map<ResourceLocation, ForkJoinTask<BlockModel>> t = new ConcurrentHashMap<>(models.size() * 2);
        tasks = t;
        for (ModelResourceLocation model : models) {
            submit(t, files, model.id());
        }
    }

    private static void submit(Map<ResourceLocation, ForkJoinTask<BlockModel>> t, Map<ResourceLocation, BlockModel> files, ResourceLocation id) {
        if (id.getPath().startsWith("builtin/")) {
            return;
        }
        ResourceLocation file = ModelBakery.MODEL_LISTER.idToFile(id);
        if (t.containsKey(file)) {
            return;
        }
        ForkJoinTask<BlockModel> task = ForkJoinTask.adapt(() -> {
            BlockModel model = files.get(file);
            if (model != null) {
                for (ResourceLocation dependency : model.getDependencies()) {
                    submit(t, files, dependency);
                }
            }
            return model;
        });
        if (t.putIfAbsent(file, task) == null) {
            ParallelWork.pool().execute(task);
        }
    }

    public static BlockModel take(Object file) {
        Map<ResourceLocation, ForkJoinTask<BlockModel>> t = tasks;
        ForkJoinTask<BlockModel> task = t == null ? null : t.remove(file);
        if (task == null) {
            return null;
        }
        try {
            BlockModel model = task.get(PATIENCE_SECONDS, TimeUnit.SECONDS);
            if (model != null) {
                TAKEN.incrementAndGet();
            }
            return model;
        } catch (TimeoutException e) {
            tasks = null;
            LogUtils.getLogger().warn("Models parsed on other threads made no progress at {}; they are parsed one after another", file);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | RuntimeException e) {
            return null;
        }
    }

    public static void end() {
        if (tasks != null) {
            tasks = null;
            LaunchBridge.mark("models.additional parsed ahead (" + TAKEN.get() + " files, " + (System.nanoTime() - started) / 1_000_000L + " ms)");
        }
    }
}
