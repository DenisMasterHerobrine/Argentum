package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;

public final class BlockStateCaches {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MIN_BLOCKS = 64;
    private static final ThreadLocal<List<Runnable>> DEFERRED = new ThreadLocal<>();

    // Usually one block; more if they share a cache.
    private record Task(List<Integer> indexes, List<Block> list) {
        int states() {
            int states = 0;
            for (int index : this.indexes) {
                states += this.list.get(index).getStateDefinition().getPossibleStates().size();
            }
            return states;
        }

        @Override
        public String toString() {
            String first = String.valueOf(this.list.get(this.indexes.get(0)));
            return this.indexes.size() == 1 ? first : first + " and " + (this.indexes.size() - 1) + " more of its kind";
        }
    }

    private record Longest(long nanos, String what) {}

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
        Map<Object, Task> sharing = new HashMap<>();
        Map<Class<?>, Set<Object>> known = new HashMap<>();
        List<List<Runnable>> deferred = new ArrayList<>(list.size());
        int states = 0;
        for (int i = 0; i < list.size(); i++) {
            if (i >= sequential) {
                Set<Object> owners = owners(list.get(i).getClass(), known);
                Task task = null;
                for (Object owner : owners) {
                    Task other = sharing.get(owner);
                    if (task == null) {
                        task = other;
                    } else if (other != null && other != task) {
                        merge(other, task, tasks, sharing);
                    }
                }
                if (task == null) {
                    task = new Task(new ArrayList<>(1), list);
                    tasks.add(task);
                }
                for (Object owner : owners) {
                    sharing.put(owner, task);
                }
                task.indexes().add(i);
            }
            deferred.add(new ArrayList<>());
            states += list.get(i).getStateDefinition().getPossibleStates().size();
        }
        long start = System.nanoTime();
        for (int i = 0; i < sequential; i++) {
            init.accept(list.get(i));
        }
        Map<Thread, ShapeAnswers> answers = new ConcurrentHashMap<>();
        // The longest first: the others fill the cores beside them.
        tasks.sort(Comparator.comparingInt(task -> -task.states()));
        AtomicReference<Longest> longest = new AtomicReference<>(new Longest(0, ""));
        List<Task> failed = ParallelWork.runCollectingFailures(tasks, task -> {
            long taskStart = System.nanoTime();
            ShapeAnswers.use(answers.computeIfAbsent(Thread.currentThread(), t -> new ShapeAnswers()));
            try {
                for (int index : task.indexes()) {
                    DEFERRED.set(deferred.get(index));
                    init.accept(list.get(index));
                }
            } finally {
                DEFERRED.remove();
                ShapeAnswers.use(null);
                long took = System.nanoTime() - taskStart;
                longest.accumulateAndGet(new Longest(took, task.toString()), (a, b) -> a.nanos() >= b.nanos() ? a : b);
            }
        }, "Block state cache initialisation");
        long parallel = System.nanoTime() - start;
        Set<Integer> redo = new HashSet<>();
        for (Task task : failed) {
            redo.addAll(task.indexes());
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
        LaunchBridge.mark(String.format("%s (parallel, %d blocks in %d groups, %d states, %d redone sequentially, %d ms parallel + %d ms sequential; longest: %s, %d ms)",
                label, list.size(), tasks.size(), states, redo.size(), parallel / 1_000_000L, (System.nanoTime() - start - parallel) / 1_000_000L,
                longest.get().what(), longest.get().nanos() / 1_000_000L));
    }

    private static void initCaches(Block block) {
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            state.initCache();
        }
    }

    private static void merge(Task from, Task into, List<Task> tasks, Map<Object, Task> sharing) {
        into.indexes().addAll(from.indexes());
        into.indexes().sort(null);
        tasks.removeIf(task -> task == from);
        sharing.replaceAll((owner, task) -> task == from ? into : task);
    }

    // Blocks with an owner in common stay on one thread. Owners are the mods whose code the block runs: they keep caches wherever they like, and a map
    // filled by several threads can loop forever. A mixin can also put such a map into a vanilla class.
    private static Set<Object> owners(Class<?> type, Map<Class<?>, Set<Object>> known) {
        if (type == null || type.getName().startsWith("java.")) {
            return Set.of();
        }
        Set<Object> owners = known.get(type);
        if (owners == null) {
            boolean vanilla = type.getName().startsWith("net.minecraft.");
            owners = new HashSet<>(owners(type.getSuperclass(), known));
            for (Class<?> parent : type.getInterfaces()) {
                // NeoForge and mods give every vanilla block interfaces of theirs: that alone does not tie all blocks together.
                if (!vanilla || parent.getName().startsWith("net.minecraft.")) {
                    owners.addAll(owners(parent, known));
                } else if (hasSharedCache(parent)) {
                    owners.add(parent);
                }
            }
            if (!vanilla) {
                owners.add(/*? if fabric {*/ /*jarOf(type) *//*?} else {*/ type.getModule() /*?}*/);
            } else if (hasSharedCache(type)) {
                owners.add(type);
                LOGGER.debug("{} keeps a map its blocks may share; their caches are computed on one thread", type.getName());
            }
            known.put(type, owners);
        }
        return owners;
    }

    //? if fabric {
    /*// All mods are in one module there.
    private static Object jarOf(Class<?> type) {
        java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
        return source == null || source.getLocation() == null ? type.getModule() : source.getLocation().toString();
    }
    *///?}

    private static boolean hasSharedCache(Class<?> block) {
        try {
            for (Field field : block.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) && Map.class.isAssignableFrom(field.getType()) && field.trySetAccessible()
                        && field.get(null) instanceof Map<?, ?> map && !(map instanceof ConcurrentMap)
                        && (map.isEmpty() || map.keySet().iterator().next() instanceof BlockState)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("Could not look for shared caches in {}", block.getName(), t);
        }
        return false;
    }

    private static volatile Boolean safe;

    private static boolean knownSafe() {
        Boolean s = safe;
        if (s == null) {
            s = true;
            try {
                if (OtherMods.loaded("ferritecore") && OtherMods.majorVersion("ferritecore") != OtherMods.FERRITECORE) {
                    LOGGER.warn("FerriteCore {} is not a tested version ({}.x); block state caches are computed sequentially",
                            OtherMods.version("ferritecore"), OtherMods.FERRITECORE);
                    s = false;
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
