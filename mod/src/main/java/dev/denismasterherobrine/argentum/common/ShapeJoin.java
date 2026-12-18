package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.IndexMerger;

public final class ShapeJoin {
    private static final boolean VERIFY = LaunchBridge.feature("verify", false);
    private static final int MAX_CELLS = 1 << 20;
    private static final AtomicInteger CHECKED = new AtomicInteger();

    private ShapeJoin() {}

    public static boolean verifying() {
        return VERIFY;
    }

    public static void compared(boolean same, boolean joined) {
        if (joined && !same) {
            LogUtils.getLogger().error("VERIFY MISMATCH: a voxel shape join differs");
        }
        if (CHECKED.incrementAndGet() == 10_000) {
            LaunchBridge.mark("shapes.joins compared (10000)");
        }
    }

    public static final class Axis implements IndexMerger.IndexConsumer {
        int[] first;
        int[] second;
        int[] result;
        int size;

        Axis(int expected) {
            int capacity = Math.max(8, expected);
            this.first = new int[capacity];
            this.second = new int[capacity];
            this.result = new int[capacity];
        }

        @Override
        public boolean merge(int a, int b, int r) {
            int n = this.size;
            if (n == this.first.length) {
                this.first = Arrays.copyOf(this.first, n * 2);
                this.second = Arrays.copyOf(this.second, n * 2);
                this.result = Arrays.copyOf(this.result, n * 2);
            }
            this.first[n] = a;
            this.second[n] = b;
            this.result[n] = r;
            this.size = n + 1;
            return true;
        }

        public static Axis of(IndexMerger merger) {
            Axis axis = new Axis(merger.size());
            merger.forMergedIndexes(axis);
            return axis;
        }
    }

    public static final class Cells {
        final long[] words;
        final int xSize;
        final int ySize;
        final int zSize;

        private Cells(long[] words, int xSize, int ySize, int zSize) {
            this.words = words;
            this.xSize = xSize;
            this.ySize = ySize;
            this.zSize = zSize;
        }

        public static Cells of(DiscreteVoxelShape shape, BitSet storage) {
            int x = shape.getXSize();
            int y = shape.getYSize();
            int z = shape.getZSize();
            long cells = (long) x * y * z;
            if (cells > MAX_CELLS) {
                return null;
            }
            int words = (int) (cells + 63 >> 6);
            if (storage != null) {
                long[] w = storage.toLongArray();
                return new Cells(w.length == words ? w : Arrays.copyOf(w, words), x, y, z);
            }
            long[] w = new long[words];
            int i = 0;
            for (int a = 0; a < x; a++) {
                for (int b = 0; b < y; b++) {
                    for (int c = 0; c < z; c++, i++) {
                        if (shape.isFull(a, b, c)) {
                            w[i >> 6] |= 1L << i;
                        }
                    }
                }
            }
            return new Cells(w, x, y, z);
        }
    }

    public record Joined(long[] words, int[] bounds) {}

    public static Joined join(Cells a, Cells b, Axis x, Axis y, Axis z, int xSize, int ySize, int zSize, BooleanOp operator) {
        boolean[] truth = {operator.apply(false, false), operator.apply(false, true), operator.apply(true, false), operator.apply(true, true)};
        long[] words = new long[(int) ((long) xSize * ySize * zSize + 63 >> 6)];
        int xMin = Integer.MAX_VALUE;
        int yMin = Integer.MAX_VALUE;
        int zMin = Integer.MAX_VALUE;
        int xMax = Integer.MIN_VALUE;
        int yMax = Integer.MIN_VALUE;
        int zMax = Integer.MIN_VALUE;
        long[] aw = a.words;
        long[] bw = b.words;
        int[] az = z.first;
        int[] bz = z.second;
        int[] rz = z.result;
        int steps = z.size;
        int aSize = a.zSize;
        int bSize = b.zSize;
        for (int i = 0; i < x.size; i++) {
            int ax = x.first[i];
            int bx = x.second[i];
            int rx = x.result[i];
            boolean aInX = ax >= 0 && ax < a.xSize;
            boolean bInX = bx >= 0 && bx < b.xSize;
            boolean anyY = false;
            for (int j = 0; j < y.size; j++) {
                int ay = y.first[j];
                int by = y.second[j];
                int ry = y.result[j];
                boolean aIn = aInX && ay >= 0 && ay < a.ySize;
                boolean bIn = bInX && by >= 0 && by < b.ySize;
                int aRow = (ax * a.ySize + ay) * aSize;
                int bRow = (bx * b.ySize + by) * bSize;
                int rRow = (rx * ySize + ry) * zSize;
                boolean anyZ = false;
                for (int k = 0; k < steps; k++) {
                    int full = 0;
                    if (aIn) {
                        int c = az[k];
                        if (c >= 0 && c < aSize) {
                            int cell = aRow + c;
                            full = (int) (aw[cell >> 6] >>> cell & 1L) << 1;
                        }
                    }
                    if (bIn) {
                        int c = bz[k];
                        if (c >= 0 && c < bSize) {
                            int cell = bRow + c;
                            full |= (int) (bw[cell >> 6] >>> cell & 1L);
                        }
                    }
                    if (truth[full]) {
                        int r = rz[k];
                        int cell = rRow + r;
                        words[cell >> 6] |= 1L << cell;
                        zMin = Math.min(zMin, r);
                        zMax = Math.max(zMax, r);
                        anyZ = true;
                    }
                }
                if (anyZ) {
                    yMin = Math.min(yMin, ry);
                    yMax = Math.max(yMax, ry);
                    anyY = true;
                }
            }
            if (anyY) {
                xMin = Math.min(xMin, rx);
                xMax = Math.max(xMax, rx);
            }
        }
        return new Joined(words, new int[] {xMin, yMin, zMin, xMax + 1, yMax + 1, zMax + 1});
    }
}
