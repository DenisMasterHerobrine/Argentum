package dev.denismasterherobrine.argentum.common;

import com.google.common.collect.ImmutableMap;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class WallShapeTemplates {
    private static final Map<List<Float>, VoxelShape[]> TEMPLATES = new ConcurrentHashMap<>();
    private static final AtomicInteger REUSED = new AtomicInteger();

    private WallShapeTemplates() {}

    public static boolean enabled() {
        return LaunchBridge.feature("shared_block_shapes", true);
    }

    private static List<Float> key(float a, float b, float c, float d, float e, float f) {
        return List.of(a, b, c, d, e, f);
    }

    private static int index(boolean up, WallSide east, WallSide north, WallSide west, WallSide south) {
        return (((up ? 1 : 0) * 3 + east.ordinal()) * 3 + north.ordinal()) * 9 + west.ordinal() * 3 + south.ordinal();
    }

    public static VoxelShape[] get(float a, float b, float c, float d, float e, float f) {
        return enabled() ? TEMPLATES.get(key(a, b, c, d, e, f)) : null;
    }

    public static void remember(float a, float b, float c, float d, float e, float f, Map<BlockState, VoxelShape> built) {
        if (!enabled() || built == null) {
            return;
        }
        VoxelShape[] template = new VoxelShape[162];
        for (Map.Entry<BlockState, VoxelShape> entry : built.entrySet()) {
            BlockState state = entry.getKey();
            if (!state.hasProperty(WallBlock.UP) || !state.hasProperty(WallBlock.EAST_WALL) || !state.hasProperty(WallBlock.NORTH_WALL)
                    || !state.hasProperty(WallBlock.WEST_WALL) || !state.hasProperty(WallBlock.SOUTH_WALL)) {
                return;
            }
            int i = index(state.getValue(WallBlock.UP), state.getValue(WallBlock.EAST_WALL), state.getValue(WallBlock.NORTH_WALL),
                    state.getValue(WallBlock.WEST_WALL), state.getValue(WallBlock.SOUTH_WALL));
            if (template[i] != null && template[i] != entry.getValue()) {
                return;
            }
            template[i] = entry.getValue();
        }
        for (VoxelShape shape : template) {
            if (shape == null) {
                return;
            }
        }
        TEMPLATES.putIfAbsent(key(a, b, c, d, e, f), template);
    }

    private static final ThreadLocal<Map<BlockState, VoxelShape>> EXPECTED = new ThreadLocal<>();
    private static final AtomicInteger MISMATCHES = new AtomicInteger();

    public static boolean verifying() {
        return LaunchBridge.feature("verify", false);
    }

    public static void expect(Map<BlockState, VoxelShape> map) {
        EXPECTED.set(map);
    }

    public static void checkExpected(Map<BlockState, VoxelShape> vanilla) {
        Map<BlockState, VoxelShape> mine = EXPECTED.get();
        if (mine == null) {
            return;
        }
        EXPECTED.remove();
        boolean same = vanilla != null && List.copyOf(mine.keySet()).equals(List.copyOf(vanilla.keySet()));
        if (same) {
            for (Map.Entry<BlockState, VoxelShape> e : vanilla.entrySet()) {
                if (!mine.get(e.getKey()).toAabbs().equals(e.getValue().toAabbs())) {
                    same = false;
                    break;
                }
            }
        }
        if (!same && MISMATCHES.incrementAndGet() <= 5) {
            com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: wall shapes from the template differ from vanilla's for {}",
                    vanilla == null || vanilla.isEmpty() ? "?" : vanilla.keySet().iterator().next().getBlock());
        }
    }

    public static Map<BlockState, VoxelShape> build(BlockState defaultState, VoxelShape[] template) {
        ImmutableMap.Builder<BlockState, VoxelShape> builder = ImmutableMap.builder();
        for (Boolean up : WallBlock.UP.getPossibleValues()) {
            for (WallSide east : WallBlock.EAST_WALL.getPossibleValues()) {
                for (WallSide north : WallBlock.NORTH_WALL.getPossibleValues()) {
                    for (WallSide west : WallBlock.WEST_WALL.getPossibleValues()) {
                        for (WallSide south : WallBlock.SOUTH_WALL.getPossibleValues()) {
                            VoxelShape shape = template[index(up, east, north, west, south)];
                            BlockState state = defaultState.setValue(WallBlock.UP, up).setValue(WallBlock.EAST_WALL, east)
                                    .setValue(WallBlock.WEST_WALL, west).setValue(WallBlock.NORTH_WALL, north).setValue(WallBlock.SOUTH_WALL, south);
                            builder.put(state.setValue(WallBlock.WATERLOGGED, false), shape);
                            builder.put(state.setValue(WallBlock.WATERLOGGED, true), shape);
                        }
                    }
                }
            }
        }
        if (REUSED.incrementAndGet() == 1) {
            LaunchBridge.mark("compat.wall_shapes reused (first wall block with the same dimensions)");
        }
        return builder.build();
    }
}
