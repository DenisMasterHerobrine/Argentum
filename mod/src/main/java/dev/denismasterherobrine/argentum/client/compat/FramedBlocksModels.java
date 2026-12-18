package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class FramedBlocksModels {
    private static final String PACKAGE = "xfacthd.framedblocks.client.modelwrapping.";

    private record Handles(MethodHandle getHandler, MethodHandle visitedStates, MethodHandle getMerger, MethodHandle apply) {}

    private static final class Walk {
        Block block;
        Map<?, ?> visited;
        Object merger;
        int skipped;
    }

    private static final ThreadLocal<Walk> WALK = new ThreadLocal<>();
    private static volatile Handles handles;
    private static volatile boolean broken;

    private FramedBlocksModels() {}

    public static void begin() {
        if (!broken) {
            WALK.set(new Walk());
        }
    }

    public static void end() {
        Walk w = WALK.get();
        WALK.remove();
        if (w != null && w.skipped > 0) {
            LaunchBridge.mark("compat.framedblocks.base_models skipped (" + w.skipped + " that are not used)");
        }
    }

    public static boolean baseModelUnused(BlockState state) {
        Walk w = WALK.get();
        if (w == null || state == null || broken) {
            return false;
        }
        try {
            Handles h = handles();
            if (w.block != state.getBlock()) {
                Object handler = h.getHandler().invoke(state.getBlock());
                w.visited = (Map<?, ?>) h.visitedStates().invoke(handler);
                w.merger = h.getMerger().invoke(handler);
                w.block = state.getBlock();
            }
            if (w.visited.containsKey((BlockState) h.apply().invoke(w.merger, state))) {
                w.skipped++;
                return true;
            }
            return false;
        } catch (Throwable t) {
            broken = true;
            LogUtils.getLogger().info("FramedBlocks' models are wrapped as usual ({})", t.toString());
            return false;
        }
    }

    private static Handles handles() throws ReflectiveOperationException {
        Handles h = handles;
        if (h == null) {
            ClassLoader cl = FramedBlocksModels.class.getClassLoader();
            Class<?> manager = Class.forName(PACKAGE + "ModelWrappingManager", false, cl);
            Class<?> handler = Class.forName(PACKAGE + "ModelWrappingHandler", false, cl);
            Class<?> merger = Class.forName("xfacthd.framedblocks.api.model.wrapping.statemerger.StateMerger", false, cl);
            MethodHandles.Lookup l = MethodHandles.privateLookupIn(handler, MethodHandles.lookup());
            h = new Handles(
                    MethodHandles.publicLookup().findStatic(manager, "getHandler", MethodType.methodType(handler, Block.class))
                            .asType(MethodType.methodType(Object.class, Block.class)),
                    l.findGetter(handler, "visitedStates", Map.class).asType(MethodType.methodType(Map.class, Object.class)),
                    l.findVirtual(handler, "getStateMerger", MethodType.methodType(merger)).asType(MethodType.methodType(Object.class, Object.class)),
                    MethodHandles.publicLookup().findVirtual(merger, "apply", MethodType.methodType(BlockState.class, BlockState.class))
                            .asType(MethodType.methodType(BlockState.class, Object.class, BlockState.class)));
            handles = h;
        }
        return h;
    }
}
