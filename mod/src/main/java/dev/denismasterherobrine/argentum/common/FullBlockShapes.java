package dev.denismasterherobrine.argentum.common;

import com.google.common.cache.LoadingCache;
import java.util.IdentityHashMap;
import java.util.concurrent.ForkJoinWorkerThread;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class FullBlockShapes {
    private static final int LOCAL_LIMIT = 4096;
    private static final ThreadLocal<IdentityHashMap<VoxelShape, Boolean>> LOCAL = ThreadLocal.withInitial(IdentityHashMap::new);

    private FullBlockShapes() {}

    public static boolean onWorker() {
        return Thread.currentThread() instanceof ForkJoinWorkerThread worker && ParallelWork.isPool(worker.getPool());
    }

    public static boolean isFull(LoadingCache<VoxelShape, Boolean> cache, VoxelShape shape) {
        IdentityHashMap<VoxelShape, Boolean> local = LOCAL.get();
        Boolean full = local.get(shape);
        if (full == null) {
            full = cache.getIfPresent(shape);
            if (full == null) {
                full = !Shapes.joinIsNotEmpty(Shapes.block(), shape, BooleanOp.NOT_SAME);
            }
            if (local.size() >= LOCAL_LIMIT) {
                local.clear();
            }
            local.put(shape, full);
        }
        return full;
    }
}
