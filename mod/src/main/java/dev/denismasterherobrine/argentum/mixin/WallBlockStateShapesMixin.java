package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.StateShapeTemplates;
import java.util.List;
import java.util.function.Function;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(WallBlock.class)
public abstract class WallBlockStateShapesMixin {
    @WrapOperation(method = "makeShapes", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/WallBlock;getShapeForEachState(Ljava/util/function/Function;[Lnet/minecraft/world/level/block/state/properties/Property;)Ljava/util/function/Function;"))
    private Function<BlockState, VoxelShape> argentum$shapesFromTemplate(WallBlock block, Function<BlockState, VoxelShape> calculator, Property<?>[] ignored,
                                                                         Operation<Function<BlockState, VoxelShape>> original,
                                                                         float postHeight, float wallTop) {
        return StateShapeTemplates.build("wall", block, List.of(postHeight, wallTop), ignored, calculator, c -> original.call(block, c, ignored));
    }
}
