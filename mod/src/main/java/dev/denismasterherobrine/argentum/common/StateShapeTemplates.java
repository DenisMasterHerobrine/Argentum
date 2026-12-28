package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class StateShapeTemplates {
    private static final Map<Key, List<VoxelShape>> TEMPLATES = new ConcurrentHashMap<>();
    private static final AtomicInteger REUSED = new AtomicInteger();
    private static final AtomicInteger MISMATCHES = new AtomicInteger();

    // The states of two blocks come in the same order when their properties are the same.
    private record Key(String kind, List<Float> dimensions, List<Property<?>> properties, List<Property<?>> ignored) {}

    private StateShapeTemplates() {}

    // calculator: what the game asks for the shape of each state, in the order of the block's states.
    public static Function<BlockState, VoxelShape> build(String kind, Block block, List<Float> dimensions, Property<?>[] ignored,
                                                         Function<BlockState, VoxelShape> calculator,
                                                         Function<Function<BlockState, VoxelShape>, Function<BlockState, VoxelShape>> game) {
        Key key = new Key(kind, dimensions, List.copyOf(block.getStateDefinition().getProperties()), List.of(ignored));
        List<VoxelShape> template = TEMPLATES.get(key);
        if (template != null && LaunchBridge.feature("verify", false)) {
            verify(block, template, calculator, game);
        }
        List<VoxelShape> built = new ArrayList<>();
        if (template != null) {
            Function<BlockState, VoxelShape> shapes = game.apply(state -> {
                int i = built.size();
                VoxelShape shape = i < template.size() ? template.get(i) : calculator.apply(state);
                built.add(shape);
                return shape;
            });
            if (built.size() == template.size()) {
                if (REUSED.incrementAndGet() == 1) {
                    LaunchBridge.mark("compat.block_shapes reused (first wall, fence or pane with the same dimensions)");
                }
                return shapes;
            }
            built.clear();
        }
        Function<BlockState, VoxelShape> shapes = game.apply(state -> {
            VoxelShape shape = calculator.apply(state);
            built.add(shape);
            return shape;
        });
        if (!built.contains(null)) {
            TEMPLATES.putIfAbsent(key, List.copyOf(built));
        }
        return shapes;
    }

    private static void verify(Block block, List<VoxelShape> template, Function<BlockState, VoxelShape> calculator,
                               Function<Function<BlockState, VoxelShape>, Function<BlockState, VoxelShape>> game) {
        List<VoxelShape> theirs = new ArrayList<>();
        game.apply(state -> {
            VoxelShape shape = calculator.apply(state);
            theirs.add(shape);
            return shape;
        });
        boolean same = theirs.size() == template.size();
        for (int i = 0; same && i < theirs.size(); i++) {
            same = theirs.get(i).toAabbs().equals(template.get(i).toAabbs());
        }
        if (!same && MISMATCHES.incrementAndGet() <= 5) {
            LogUtils.getLogger().error("VERIFY MISMATCH: block shapes from the template differ from vanilla's for {}", block);
        }
    }
}
