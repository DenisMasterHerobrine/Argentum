package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.ShapeJoin;
import java.util.BitSet;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.IndexMerger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BitSetDiscreteVoxelShape.class)
public abstract class BitSetDiscreteVoxelShapeMixin extends DiscreteVoxelShape {
    @Shadow
    @Final
    private BitSet storage;
    @Shadow
    private int xMin;
    @Shadow
    private int yMin;
    @Shadow
    private int zMin;
    @Shadow
    private int xMax;
    @Shadow
    private int yMax;
    @Shadow
    private int zMax;

    private BitSetDiscreteVoxelShapeMixin() {
        super(0, 0, 0);
    }

    @Inject(method = "join", at = @At("HEAD"), cancellable = true)
    private static void argentum$join(DiscreteVoxelShape first, DiscreteVoxelShape second, IndexMerger x, IndexMerger y, IndexMerger z, BooleanOp operator,
                                      CallbackInfoReturnable<BitSetDiscreteVoxelShape> cir) {
        if (!ShapeJoin.verifying()) {
            BitSetDiscreteVoxelShape joined = argentum$joined(first, second, x, y, z, operator);
            if (joined != null) {
                cir.setReturnValue(joined);
            }
        }
    }

    @Inject(method = "join", at = @At("RETURN"))
    private static void argentum$verify(DiscreteVoxelShape first, DiscreteVoxelShape second, IndexMerger x, IndexMerger y, IndexMerger z, BooleanOp operator,
                                        CallbackInfoReturnable<BitSetDiscreteVoxelShape> cir) {
        if (ShapeJoin.verifying()) {
            BitSetDiscreteVoxelShape mine = argentum$joined(first, second, x, y, z, operator);
            ShapeJoin.compared(mine == null || argentum$same(cir.getReturnValue(), mine), mine != null);
        }
    }

    @Unique
    private static boolean argentum$same(BitSetDiscreteVoxelShape one, BitSetDiscreteVoxelShape other) {
        BitSetDiscreteVoxelShapeMixin a = (BitSetDiscreteVoxelShapeMixin) (Object) one;
        BitSetDiscreteVoxelShapeMixin b = (BitSetDiscreteVoxelShapeMixin) (Object) other;
        return a.storage.equals(b.storage) && a.xSize == b.xSize && a.ySize == b.ySize && a.zSize == b.zSize && a.xMin == b.xMin && a.yMin == b.yMin
                && a.zMin == b.zMin && a.xMax == b.xMax && a.yMax == b.yMax && a.zMax == b.zMax;
    }

    @Unique
    private static BitSetDiscreteVoxelShape argentum$joined(DiscreteVoxelShape first, DiscreteVoxelShape second, IndexMerger x, IndexMerger y, IndexMerger z,
                                                            BooleanOp operator) {
        ShapeJoin.Cells a = ShapeJoin.Cells.of(first, argentum$storage(first));
        ShapeJoin.Cells b = ShapeJoin.Cells.of(second, argentum$storage(second));
        if (a == null || b == null) {
            return null;
        }
        BitSetDiscreteVoxelShape shape = new BitSetDiscreteVoxelShape(x.size() - 1, y.size() - 1, z.size() - 1);
        BitSetDiscreteVoxelShapeMixin result = (BitSetDiscreteVoxelShapeMixin) (Object) shape;
        ShapeJoin.Joined joined = ShapeJoin.join(a, b, ShapeJoin.Axis.of(x), ShapeJoin.Axis.of(y), ShapeJoin.Axis.of(z),
                result.xSize, result.ySize, result.zSize, operator);
        result.storage.or(BitSet.valueOf(joined.words()));
        int[] bounds = joined.bounds();
        result.xMin = bounds[0];
        result.yMin = bounds[1];
        result.zMin = bounds[2];
        result.xMax = bounds[3];
        result.yMax = bounds[4];
        result.zMax = bounds[5];
        return shape;
    }

    @Unique
    private static BitSet argentum$storage(DiscreteVoxelShape shape) {
        return shape instanceof BitSetDiscreteVoxelShape ? ((BitSetDiscreteVoxelShapeMixin) (Object) shape).storage : null;
    }
}
