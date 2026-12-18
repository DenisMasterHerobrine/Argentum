package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.MoreCullingLazyShapes;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = BlockBehaviour.BlockStateBase.class, priority = 1500)
public abstract class MoreCullingLazyShapesMixin {
    @Shadow(remap = false)
    private VoxelShape[] moreculling$cullingShapesByFace;

    // Only set once the array is complete: MoreCulling publishes it empty.
    @Unique
    private volatile boolean argentum$facesReady;

    @Inject(method = "moreculling$initShapeCache()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void argentum$deferFaceShapes(CallbackInfo ci) {
        if (MoreCullingLazyShapes.defer()) {
            synchronized (this) {
                this.argentum$facesReady = false;
                this.moreculling$cullingShapesByFace = MoreCullingLazyShapes.PENDING;
            }
            ci.cancel();
        }
    }

    @Inject(method = "moreculling$getFaceCullingShape(Lnet/minecraft/core/Direction;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
            at = @At("HEAD"), remap = false)
    private void argentum$fillFaceShapesOnFirstRead(Direction direction, CallbackInfoReturnable<VoxelShape> cir) {
        if (this.argentum$facesReady) {
            return;
        }
        synchronized (this) {
            if (!this.argentum$facesReady) {
                if (this.moreculling$cullingShapesByFace == MoreCullingLazyShapes.PENDING) {
                    MoreCullingLazyShapes.fill(this);
                }
                this.argentum$facesReady = true;
            }
        }
    }
}
