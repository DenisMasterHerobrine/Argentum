package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.ShapeAnswers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = {"net.minecraft.world.level.block.SupportType$1", "net.minecraft.world.level.block.SupportType$2", "net.minecraft.world.level.block.SupportType$3"})
public abstract class SupportTypeMixin {
    @WrapOperation(method = "isSupporting", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;getBlockSupportShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
    private VoxelShape argentum$oncePerState(BlockState state, BlockGetter level, BlockPos pos, Operation<VoxelShape> original) {
        return ShapeAnswers.supportShape(state, level, pos, () -> original.call(state, level, pos));
    }

    @WrapOperation(method = "isSupporting", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"))
    private boolean argentum$oncePerShape(VoxelShape face, VoxelShape support, BooleanOp op, Operation<Boolean> original) {
        return ShapeAnswers.joinIsNotEmpty(face, support, op, () -> original.call(face, support, op));
    }
}
