package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import dev.denismasterherobrine.argentum.mixin.client.BlockModelShaperAccessor;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.slf4j.Logger;

public final class SophisticatedBackpacksCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String BAKED_MODEL = "net.p3pp3rf1y.sophisticatedbackpacks.client.render.BackpackDynamicModel$BackpackBakedModel";
    private static final String BLOCK = "net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackBlock";

    private record Combination(Object model, Direction facing, boolean leftTank, boolean rightTank, boolean battery) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Combination c && c.model == model && c.facing == facing && c.leftTank == leftTank
                    && c.rightTank == rightTank && c.battery == battery;
        }

        @Override
        public int hashCode() {
            return ((System.identityHashCode(model) * 31 + facing.ordinal()) * 8) + (leftTank ? 1 : 0) + (rightTank ? 2 : 0) + (battery ? 4 : 0);
        }
    }

    private record Handles(MethodHandle getShape, Property<Direction> facing, Property<Boolean> leftTank, Property<Boolean> rightTank, Property<Boolean> battery) {}

    private static volatile Handles handles;
    private static volatile boolean broken;

    private SophisticatedBackpacksCompat() {}

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> Property<T> property(Class<?> owner, String name) throws ReflectiveOperationException {
        return (Property<T>) owner.getField(name).get(null);
    }

    public static void warmShapeCaches() {
        if (broken || Minecraft.getInstance().getBlockRenderer() == null) {
            return;
        }
        Handles h = handles;
        try {
            if (h == null) {
                ClassLoader cl = SophisticatedBackpacksCompat.class.getClassLoader();
                Class<?> model = Class.forName(BAKED_MODEL, false, cl);
                Class<?> block = Class.forName(BLOCK, false, cl);
                MethodHandle getShape = MethodHandles.lookup().findVirtual(model, "getShape",
                                MethodType.methodType(Optional.class, Direction.class, boolean.class, boolean.class, boolean.class))
                        .asType(MethodType.methodType(Optional.class, Object.class, Direction.class, boolean.class, boolean.class, boolean.class));
                h = new Handles(getShape, property(block, "FACING"), property(block, "LEFT_TANK"), property(block, "RIGHT_TANK"), property(block, "BATTERY"));
                handles = h;
            }
        } catch (ReflectiveOperationException | ClassCastException e) {
            broken = true;
            LOGGER.warn("Sophisticated Backpacks' model API does not match; its shapes are built sequentially", e);
            return;
        }
        Set<Combination> unique = new HashSet<>();
        Set<BakedModel> models = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<BlockState, BakedModel> e : ((BlockModelShaperAccessor) Minecraft.getInstance().getBlockRenderer().getBlockModelShaper()).argentum$getModels().entrySet()) {
            BlockState state = e.getKey();
            BakedModel model = e.getValue();
            if (model.getClass().getName().equals(BAKED_MODEL) && state.hasProperty(h.facing()) && state.hasProperty(h.leftTank())
                    && state.hasProperty(h.rightTank()) && state.hasProperty(h.battery())) {
                models.add(model);
                unique.add(new Combination(model, state.getValue(h.facing()), state.getValue(h.leftTank()), state.getValue(h.rightTank()), state.getValue(h.battery())));
            }
        }
        List<Combination> combinations = new ArrayList<>(unique);
        MethodHandle getShape = h.getShape();
        long start = System.nanoTime();
        ParallelWork.runCollectingFailures(combinations, c -> {
            try {
                Optional<?> ignored = (Optional<?>) getShape.invokeExact(c.model(), c.facing(), c.leftTank(), c.rightTank(), c.battery());
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }, "Sophisticated Backpacks shape");
        LaunchBridge.mark(String.format("compat.sophisticatedbackpacks.shapes (%d models, %d shapes, %d ms)",
                models.size(), combinations.size(), (System.nanoTime() - start) / 1_000_000L));
    }
}
