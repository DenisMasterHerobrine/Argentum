package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import dev.denismasterherobrine.argentum.mixin.client.BlockModelShaperAccessor;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.slf4j.Logger;

public final class MoreCullingCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String REGISTERING_HANDLER = "moreculling$onBlockRenderManagerInitialized";

    private static int registered;
    private static volatile MethodHandle initShapeCache;
    private static volatile MethodHandle resetTranslucencyCache;

    private MoreCullingCompat() {}

    public static PreparableReloadListener wrap(PreparableReloadListener listener) {
        if (!(listener instanceof ResourceManagerReloadListener) || !registeredByMoreCulling()) {
            return listener;
        }
        try {
            if (initShapeCache == null) {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                ClassLoader cl = MoreCullingCompat.class.getClassLoader();
                Class<?> shapeCache = Class.forName("ca.fxco.moreculling.api.blockstate.StateCullingShapeCache", false, cl);
                Class<?> bakedOpacity = Class.forName("ca.fxco.moreculling.api.model.BakedOpacity", false, cl);
                initShapeCache = lookup.findVirtual(shapeCache, "moreculling$initShapeCache", MethodType.methodType(void.class))
                        .asType(MethodType.methodType(void.class, Object.class));
                resetTranslucencyCache = lookup.findVirtual(bakedOpacity, "moreculling$resetTranslucencyCache", MethodType.methodType(void.class, BlockState.class))
                        .asType(MethodType.methodType(void.class, Object.class, BlockState.class));
            }
        } catch (ReflectiveOperationException e) {
            LOGGER.warn("MoreCulling's API does not match 1.0.10; its reload listeners run unchanged", e);
            return listener;
        }
        return switch (registered++) {
            case 0 -> (ResourceManagerReloadListener) MoreCullingCompat::initShapeCaches;
            case 1 -> (ResourceManagerReloadListener) MoreCullingCompat::resetTranslucencyCaches;
            default -> {
                LOGGER.warn("Unexpected extra reload listener from MoreCulling; it runs unchanged");
                yield listener;
            }
        };
    }

    private static boolean registeredByMoreCulling() {
        return StackWalker.getInstance().walk(frames -> frames.limit(12).anyMatch(
                f -> f.getClassName().equals("net.minecraft.client.Minecraft") && f.getMethodName().contains(REGISTERING_HANDLER)));
    }

    private static void initShapeCaches(ResourceManager resourceManager) {
        List<BlockState> states = new ArrayList<>();
        Block.BLOCK_STATE_REGISTRY.forEach(states::add);
        long start = System.nanoTime();
        List<BlockState> failed = ParallelWork.runCollectingFailures(states, MoreCullingCompat::initShapeCache, "MoreCulling culling shape");
        for (BlockState state : failed) {
            initShapeCache(state);
        }
        LaunchBridge.mark(String.format("compat.moreculling.shapes (%d states, %d ms)", states.size(), (System.nanoTime() - start) / 1_000_000L));
        if (LaunchBridge.feature("verify", false)) {
            verify("culling shapes", states, MoreCullingCompat::shapeSnapshot, () -> states.forEach(MoreCullingCompat::initShapeCache));
        }
    }

    private static void initShapeCache(BlockState state) {
        try {
            initShapeCache.invokeExact((Object) state);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static void resetTranslucencyCaches(ResourceManager resourceManager) {
        Map<BlockState, BakedModel> models = ((BlockModelShaperAccessor) Minecraft.getInstance().getBlockRenderer().getBlockModelShaper()).argentum$getModels();
        List<Map.Entry<BlockState, BakedModel>> entries = new ArrayList<>(models.entrySet());
        long start = System.nanoTime();
        ParallelWork.runCollectingFailures(entries, MoreCullingCompat::resetTranslucencyCache, "MoreCulling translucency");
        LaunchBridge.mark(String.format("compat.moreculling.translucency (%d states, %d ms)", entries.size(), (System.nanoTime() - start) / 1_000_000L));
        if (LaunchBridge.feature("verify", false)) {
            List<BlockState> states = entries.stream().map(Map.Entry::getKey).toList();
            verify("translucency", states, MoreCullingCompat::translucencySnapshot, () -> entries.forEach(MoreCullingCompat::resetTranslucencyCache));
        }
    }

    private static void resetTranslucencyCache(Map.Entry<BlockState, BakedModel> entry) {
        BlockState state = entry.getKey();
        if (!state.canOcclude()) {
            try {
                resetTranslucencyCache.invokeExact((Object) entry.getValue(), state);
            } catch (Throwable ignored) {
                // MoreCulling ignores failures here too
            }
        }
    }

    private static void verify(String what, List<BlockState> states, Function<BlockState, Object> snapshot, Runnable sequential) {
        List<Object> parallel = states.stream().map(snapshot).toList();
        sequential.run();
        int mismatches = 0;
        for (int i = 0; i < states.size(); i++) {
            Object expected = snapshot.apply(states.get(i));
            if (!expected.equals(parallel.get(i))) {
                if (mismatches++ < 10) {
                    LOGGER.error("VERIFY MISMATCH: MoreCulling {} of {}: parallel {} sequential {}", what, states.get(i), parallel.get(i), expected);
                }
            }
        }
        LaunchBridge.mark("verify.moreculling." + what.replace(' ', '_') + " (" + states.size() + " states, " + mismatches + " mismatches)");
    }

    private static Object shapeSnapshot(BlockState state) {
        List<Object> faces = new ArrayList<>(6);
        try {
            for (Direction direction : Direction.values()) {
                faces.add(((VoxelShape) verifyHandles().faceCullingShape().invokeExact((Object) state, direction)).toAabbs());
            }
        } catch (Throwable t) {
            faces.add(t.toString());
        }
        return faces;
    }

    private static Object translucencySnapshot(BlockState state) {
        List<Object> flags = new ArrayList<>(12);
        try {
            for (Direction direction : Direction.values()) {
                flags.add((boolean) verifyHandles().hasTextureTranslucency().invokeExact((Object) state, direction));
                flags.add((boolean) verifyHandles().hasQuadsOnSide().invokeExact((Object) state, direction));
            }
        } catch (Throwable t) {
            flags.add(t.toString());
        }
        return flags;
    }

    private record VerifyHandles(MethodHandle faceCullingShape, MethodHandle hasTextureTranslucency, MethodHandle hasQuadsOnSide) {}

    private static volatile VerifyHandles verifyHandles;

    private static VerifyHandles verifyHandles() throws ReflectiveOperationException {
        VerifyHandles h = verifyHandles;
        if (h == null) {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            ClassLoader cl = MoreCullingCompat.class.getClassLoader();
            Class<?> shapeCache = Class.forName("ca.fxco.moreculling.api.blockstate.StateCullingShapeCache", false, cl);
            Class<?> stateCulling = Class.forName("ca.fxco.moreculling.api.blockstate.MoreStateCulling", false, cl);
            MethodType flag = MethodType.methodType(boolean.class, Object.class, Direction.class);
            h = new VerifyHandles(
                    lookup.findVirtual(shapeCache, "moreculling$getFaceCullingShape", MethodType.methodType(VoxelShape.class, Direction.class))
                            .asType(MethodType.methodType(VoxelShape.class, Object.class, Direction.class)),
                    lookup.findVirtual(stateCulling, "moreculling$hasTextureTranslucency", MethodType.methodType(boolean.class, Direction.class)).asType(flag),
                    lookup.findVirtual(stateCulling, "moreculling$hasQuadsOnSide", MethodType.methodType(boolean.class, Direction.class)).asType(flag));
            verifyHandles = h;
        }
        return h;
    }
}
