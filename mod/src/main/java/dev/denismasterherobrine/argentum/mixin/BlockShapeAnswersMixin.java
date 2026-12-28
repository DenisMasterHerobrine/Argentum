package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.common.ShapeAnswers;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Block.class)
public abstract class BlockShapeAnswersMixin {
    @WrapMethod(method = "isShapeFullBlock", require = 0)
    private static boolean argentum$oncePerShape(VoxelShape shape, Operation<Boolean> original) {
        return ShapeAnswers.isFull(shape, () -> original.call(shape));
    }
}
