package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

// What vanilla asks about a shape for every block state, kept per shape object while state caches are filled: many states share few shapes, and shapes do not change.
public final class ShapeAnswers {
    private static final ThreadLocal<ShapeAnswers> CURRENT = new ThreadLocal<>();
    // Threads that fill caches right now: the game makes shapes all the time later on.
    private static final AtomicInteger FILLING = new AtomicInteger();
    private static final boolean VERIFY = LaunchBridge.feature("verify", false);
    private static final AtomicInteger MISMATCHES = new AtomicInteger();

    private static final int MAX_MADE = 1 << 16;

    private record Join(VoxelShape other, BooleanOp op, Map<VoxelShape, Boolean> answers) {}

    private record Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}

    private record Pair(VoxelShape first, VoxelShape second, BooleanOp op) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Pair pair && pair.first == this.first && pair.second == this.second && pair.op == this.op;
        }

        @Override
        public int hashCode() {
            return (System.identityHashCode(this.first) * 31 + System.identityHashCode(this.second)) * 31 + System.identityHashCode(this.op);
        }
    }

    private final Map<VoxelShape, Boolean> full = new IdentityHashMap<>();
    private final List<Join> joins = new ArrayList<>(2);
    private final Map<Object, VoxelShape> made = new HashMap<>();
    private BlockState state;
    private VoxelShape supportShape;

    // Only the given thread asks this instance.
    public static void use(ShapeAnswers answers) {
        if (answers == null) {
            CURRENT.remove();
            FILLING.decrementAndGet();
        } else {
            CURRENT.set(answers);
            FILLING.incrementAndGet();
        }
    }

    private static ShapeAnswers current() {
        return FILLING.get() == 0 ? null : CURRENT.get();
    }

    public static boolean isFull(VoxelShape shape, BooleanSupplier original) {
        ShapeAnswers answers = current();
        return answers == null ? original.getAsBoolean() : answer(answers.full, shape, original);
    }

    public static boolean joinIsNotEmpty(VoxelShape shape, VoxelShape other, BooleanOp op, BooleanSupplier original) {
        ShapeAnswers answers = current();
        return answers == null ? original.getAsBoolean() : answer(answers.join(other, op), shape, original);
    }

    // Vanilla asks for it eighteen times in a row for every state; many mods put the shape together anew each time.
    public static VoxelShape supportShape(BlockState state, BlockGetter level, BlockPos pos, Supplier<VoxelShape> original) {
        ShapeAnswers answers = current();
        if (answers == null || level != EmptyBlockGetter.INSTANCE || pos != BlockPos.ZERO) {
            return original.get();
        }
        if (answers.state != state) {
            VoxelShape shape = original.get();
            answers.supportShape = shape;
            answers.state = state;
        } else if (VERIFY && Shapes.joinIsNotEmpty(answers.supportShape, original.get(), BooleanOp.NOT_SAME) && MISMATCHES.incrementAndGet() <= 5) {
            LogUtils.getLogger().error("VERIFY MISMATCH: {} gives another support shape each time it is asked", state);
        }
        return answers.supportShape;
    }

    // Many blocks put their shape together from the same boxes for every state, dozens of joins each time.
    public static VoxelShape box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, Supplier<VoxelShape> original) {
        ShapeAnswers answers = current();
        return answers == null ? original.get() : answers.make(new Box(minX, minY, minZ, maxX, maxY, maxZ), original);
    }

    public static VoxelShape joined(VoxelShape first, VoxelShape second, BooleanOp op, Supplier<VoxelShape> original) {
        ShapeAnswers answers = current();
        return answers == null || op != BooleanOp.OR && op != BooleanOp.ONLY_FIRST && op != BooleanOp.AND ? original.get()
                : answers.make(new Pair(first, second, op), original);
    }

    private VoxelShape make(Object from, Supplier<VoxelShape> original) {
        VoxelShape known = this.made.get(from);
        if (known == null) {
            known = original.get();
            if (this.made.size() >= MAX_MADE) {
                this.made.clear();
            }
            this.made.put(from, known);
        } else if (VERIFY && Shapes.joinIsNotEmpty(known, original.get(), BooleanOp.NOT_SAME) && MISMATCHES.incrementAndGet() <= 5) {
            LogUtils.getLogger().error("VERIFY MISMATCH: the shape kept for {} differs from vanilla's", from);
        }
        return known;
    }

    private Map<VoxelShape, Boolean> join(VoxelShape other, BooleanOp op) {
        for (Join join : this.joins) {
            if (join.other() == other && join.op() == op) {
                return join.answers();
            }
        }
        Join join = new Join(other, op, new IdentityHashMap<>());
        // Vanilla compares with two shapes of its own; whoever passes new ones each time gets no memory.
        if (this.joins.size() < 8) {
            this.joins.add(join);
        }
        return join.answers();
    }

    private static boolean answer(Map<VoxelShape, Boolean> answers, VoxelShape shape, BooleanSupplier original) {
        Boolean known = answers.get(shape);
        if (known == null) {
            known = original.getAsBoolean();
            answers.put(shape, known);
        } else if (VERIFY && known != original.getAsBoolean() && MISMATCHES.incrementAndGet() <= 5) {
            LogUtils.getLogger().error("VERIFY MISMATCH: the kept answer about shape {} differs from vanilla's", shape);
        }
        return known;
    }
}
