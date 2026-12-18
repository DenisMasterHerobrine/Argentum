package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.CrossShapeTemplates;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CrossCollisionBlock.class)
public abstract class CrossCollisionShapesMixin {
    @Inject(method = "makeShapes", at = @At("HEAD"), cancellable = true)
    private void argentum$shapesFromTemplate(float nodeWidth, float extensionWidth, float nodeHeight, float extensionBottom, float extensionHeight,
                                             CallbackInfoReturnable<VoxelShape[]> cir) {
        VoxelShape[] shapes = CrossShapeTemplates.get(nodeWidth, extensionWidth, nodeHeight, extensionBottom, extensionHeight);
        if (shapes != null) {
            cir.setReturnValue(shapes);
        }
    }

    @Inject(method = "makeShapes", at = @At("RETURN"))
    private void argentum$rememberShapes(float nodeWidth, float extensionWidth, float nodeHeight, float extensionBottom, float extensionHeight,
                                         CallbackInfoReturnable<VoxelShape[]> cir) {
        CrossShapeTemplates.remember(nodeWidth, extensionWidth, nodeHeight, extensionBottom, extensionHeight, cir.getReturnValue());
    }
}
