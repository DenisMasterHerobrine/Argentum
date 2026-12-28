package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.common.ShapeAnswers;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Shapes.class)
public abstract class ShapesMixin {
    @WrapMethod(method = "create(DDDDDD)Lnet/minecraft/world/phys/shapes/VoxelShape;", require = 0)
    private static VoxelShape argentum$sameBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, Operation<VoxelShape> original) {
        return ShapeAnswers.box(minX, minY, minZ, maxX, maxY, maxZ, () -> original.call(minX, minY, minZ, maxX, maxY, maxZ));
    }

    @WrapMethod(method = "join", require = 0)
    private static VoxelShape argentum$sameJoin(VoxelShape first, VoxelShape second, BooleanOp op, Operation<VoxelShape> original) {
        return ShapeAnswers.joined(first, second, op, () -> original.call(first, second, op));
    }
}
