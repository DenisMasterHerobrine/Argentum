package dev.denismasterherobrine.argentum.common;

import com.google.common.collect.ImmutableList;
import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinTask;
import java.util.stream.IntStream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FramedBlocksCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String API = "xfacthd.framedblocks.api.block.";

    private record Handles(Class<?> framedBlock, MethodHandle initCache, MethodHandle assign, Object empty) {}

    private record Caches(Handles handles, List<ImmutableList<BlockState>> states, Object[][] caches) {}

    private static volatile ForkJoinTask<Caches> ahead;

    private FramedBlocksCompat() {}

    private static boolean enabled() {
        return LaunchBridge.feature("mod_runtime_fixes", true) && String.valueOf(OtherMods.version("framedblocks")).startsWith("10.6.");
    }

    public static void startAhead() {
        if (enabled()) {
            ahead = ParallelWork.pool().submit(FramedBlocksCompat::compute);
        }
    }

    public static boolean initializeStateCaches() {
        ForkJoinTask<Caches> task = ahead;
        ahead = null;
        if (!enabled()) {
            return false;
        }
        long start = System.nanoTime();
        Caches c;
        try {
            c = task != null ? task.join() : compute();
            if (c == null) {
                return false;
            }
            if (LaunchBridge.feature("verify", false)) {
                verify(c);
            }
        } catch (Throwable t) {
            LOGGER.warn("FramedBlocks' state caches could not be computed on several threads; FramedBlocks computes them", t);
            return false;
        }
        try {
            ObjectOpenHashSet<Object> shared = new ObjectOpenHashSet<>();
            shared.add(c.handles().empty());
            long count = 0;
            for (int b = 0; b < c.states().size(); b++) {
                ImmutableList<BlockState> states = c.states().get(b);
                for (int i = 0; i < states.size(); i++) {
                    c.handles().assign().invoke(states.get(i), shared.addOrGet(c.caches()[b][i]));
                }
                count += states.size();
            }
            LoggerFactory.getLogger("xfacthd.framedblocks.FramedBlocks").debug("Initialized {} unique caches for {} states", shared.size(), count);
            LaunchBridge.mark("compat.framedblocks.state_caches (" + count + " states" + (task != null ? ", computed ahead" : "") + ", "
                    + (System.nanoTime() - start) / 1_000_000L + " ms here)");
            return true;
        } catch (Throwable t) {
            LOGGER.warn("FramedBlocks' state caches could not be assigned; FramedBlocks computes them", t);
            return false;
        }
    }

    private static Caches compute() throws Exception {
        Handles h = handles();
        List<Block> blocks = new ArrayList<>();
        List<ImmutableList<BlockState>> states = new ArrayList<>();
        for (Map.Entry<ResourceKey<Block>, Block> e : BuiltInRegistries.BLOCK.entrySet()) {
            if (h.framedBlock().isInstance(e.getValue())) {
                blocks.add(e.getValue());
                states.add(e.getValue().getStateDefinition().getPossibleStates());
            }
        }
        Object[][] caches = new Object[blocks.size()][];
        for (int b = 0; b < caches.length; b++) {
            caches[b] = new Object[states.get(b).size()];
            caches[b][0] = cache(h, blocks.get(b), states.get(b).get(0));
        }
        IntStream.range(0, caches.length).parallel().forEach(b -> {
            ImmutableList<BlockState> own = states.get(b);
            for (int i = 1; i < caches[b].length; i++) {
                caches[b][i] = cache(h, blocks.get(b), own.get(i));
            }
        });
        return new Caches(h, states, caches);
    }

    private static Object cache(Handles h, Block block, BlockState state) {
        try {
            return h.initCache().invoke(block, state);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static Handles handles() throws ReflectiveOperationException {
        ClassLoader cl = FramedBlocksCompat.class.getClassLoader();
        Class<?> framedBlock = Class.forName(API + "IFramedBlock", false, cl);
        Class<?> stateCache = Class.forName(API + "cache.StateCache", true, cl);
        Class<?> accessor = Class.forName(API + "cache.IStateCacheAccessor", false, cl);
        MethodHandles.Lookup l = MethodHandles.publicLookup();
        return new Handles(framedBlock,
                l.findVirtual(framedBlock, "initCache", MethodType.methodType(stateCache, BlockState.class))
                        .asType(MethodType.methodType(Object.class, Block.class, BlockState.class)),
                l.findVirtual(accessor, "framedblocks$initCache", MethodType.methodType(void.class, stateCache))
                        .asType(MethodType.methodType(void.class, BlockState.class, Object.class)),
                stateCache.getField("EMPTY").get(null));
    }

    private static void verify(Caches c) {
        for (int b = 0; b < c.states().size(); b++) {
            for (int i = 0; i < c.caches()[b].length; i++) {
                BlockState state = c.states().get(b).get(i);
                Object fresh = cache(c.handles(), state.getBlock(), state);
                if (!fresh.equals(c.caches()[b][i])) {
                    LOGGER.error("VERIFY MISMATCH: FramedBlocks' cache of {} differs", state);
                    return;
                }
            }
        }
    }
}
