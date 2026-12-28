package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.StateShapeTemplates;
import java.util.List;
import java.util.function.Function;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CrossCollisionBlock.class)
public abstract class CrossCollisionStateShapesMixin {
    @WrapOperation(method = "makeShapes", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/CrossCollisionBlock;getShapeForEachState(Ljava/util/function/Function;[Lnet/minecraft/world/level/block/state/properties/Property;)Ljava/util/function/Function;"))
    private Function<BlockState, VoxelShape> argentum$shapesFromTemplate(CrossCollisionBlock block, Function<BlockState, VoxelShape> calculator, Property<?>[] ignored,
                                                                         Operation<Function<BlockState, VoxelShape>> original,
                                                                         float postWidth, float postHeight, float wallWidth, float wallBottom, float wallTop) {
        return StateShapeTemplates.build("cross", block, List.of(postWidth, postHeight, wallWidth, wallBottom, wallTop), ignored, calculator,
                c -> original.call(block, c, ignored));
    }
}
