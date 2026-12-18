package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.slf4j.Logger;

public final class MoreCullingLazyShapes {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final VoxelShape[] PENDING = new VoxelShape[6];
    private static final ThreadLocal<Boolean> FILLING = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicInteger FILLERS = new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong DEFERRED = new AtomicLong();
    private static final AtomicLong FILLED = new AtomicLong();
    private static volatile MethodHandle initShapeCache;

    private MoreCullingLazyShapes() {}

    public static boolean defer() {
        if (FILLERS.get() != 0 && FILLING.get() != null) {
            return false;
        }
        if (DEFERRED.incrementAndGet() == 1) {
            LaunchBridge.mark("compat.moreculling.face_shapes deferred to first use");
        }
        return true;
    }

    public static void fill(Object state) {
        try {
            MethodHandle init = initShapeCache;
            if (init == null) {
                init = MethodHandles.publicLookup().findVirtual(BlockBehaviour.BlockStateBase.class, "moreculling$initShapeCache", MethodType.methodType(void.class));
                initShapeCache = init;
            }
            FILLING.set(Boolean.TRUE);
            FILLERS.incrementAndGet();
            try {
                init.invoke((BlockBehaviour.BlockStateBase) state);
            } finally {
                FILLERS.decrementAndGet();
                FILLING.remove();
            }
            FILLED.incrementAndGet();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Could not fill MoreCulling's face shapes", t);
        }
    }

    public static boolean enabled() {
        return LaunchBridge.feature("deferred_mod_work", true);
    }

    public static String summary() {
        return DEFERRED.get() + " deferred, " + FILLED.get() + " filled";
    }
}
