package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import org.slf4j.Logger;

public final class BlockStateCaches {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MIN_BLOCKS = 64;
    private static final ThreadLocal<List<Runnable>> DEFERRED = new ThreadLocal<>();

    private record Task(int index, Block block) {
        @Override
        public String toString() {
            return String.valueOf(block);
        }
    }

    private BlockStateCaches() {}

    public static List<Runnable> deferredDeduplication() {
        return DEFERRED.get();
    }

    public static boolean initCachesInParallel(Collection<Block> blocks) {
        if (blocks.size() < MIN_BLOCKS || !LaunchBridge.feature("parallel_blockstate_cache", true) || !knownSafe()) {
            return false;
        }
        run(new ArrayList<>(blocks), BlockStateCaches::initCaches, 0, "blockstates.cache");
        return true;
    }

    public static boolean initInParallel(List<Block> blocks, Consumer<Block> init, int warmUp, String label) {
        if (blocks.size() < MIN_BLOCKS || !knownSafe()) {
            return false;
        }
        run(blocks, init, warmUp, label);
        return true;
    }

    private static void run(List<Block> list, Consumer<Block> init, int warmUp, String label) {
        int sequential = Math.min(warmUp, list.size());
        List<Task> tasks = new ArrayList<>(list.size());
        List<List<Runnable>> deferred = new ArrayList<>(list.size());
        int states = 0;
        for (int i = 0; i < list.size(); i++) {
            if (i >= sequential) {
                tasks.add(new Task(i, list.get(i)));
            }
            deferred.add(new ArrayList<>());
            states += list.get(i).getStateDefinition().getPossibleStates().size();
        }
        long start = System.nanoTime();
        for (int i = 0; i < sequential; i++) {
            init.accept(list.get(i));
        }
        List<Task> failed = ParallelWork.runCollectingFailures(tasks, task -> {
            DEFERRED.set(deferred.get(task.index()));
            try {
                init.accept(task.block());
            } finally {
                DEFERRED.remove();
            }
        }, "Block state cache initialisation");
        long parallel = System.nanoTime() - start;
        Set<Integer> redo = new HashSet<>();
        for (Task task : failed) {
            redo.add(task.index());
        }
        for (int i = sequential; i < list.size(); i++) {
            if (redo.contains(i)) {
                init.accept(list.get(i));
            } else {
                for (Runnable step : deferred.get(i)) {
                    step.run();
                }
            }
        }
        LaunchBridge.mark(String.format("%s (parallel, %d blocks, %d states, %d redone sequentially, %d ms parallel + %d ms sequential)",
                label, list.size(), states, failed.size(), parallel / 1_000_000L, (System.nanoTime() - start - parallel) / 1_000_000L));
    }

    private static void initCaches(Block block) {
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            state.initCache();
        }
    }

    private static volatile Boolean safe;

    private static boolean knownSafe() {
        Boolean s = safe;
        if (s == null) {
            s = true;
            try {
                LoadingModList list = LoadingModList.get();
                ModFileInfo ferritecore = list == null ? null : list.getModFileById("ferritecore");
                if (ferritecore != null && !ferritecore.getMods().isEmpty()) {
                    int major = ferritecore.getMods().getFirst().getVersion().getMajorVersion();
                    if (major != 7) {
                        LOGGER.warn("FerriteCore {} is not a tested version (7.x); block state caches are computed sequentially",
                                ferritecore.getMods().getFirst().getVersion());
                        s = false;
                    }
                }
            } catch (Throwable t) {
                LOGGER.warn("Could not check the FerriteCore version; block state caches are computed sequentially", t);
                s = false;
            }
            safe = s;
        }
        return s;
    }
}
