package dev.denismasterherobrine.argentum.mixin;

import com.google.common.cache.LoadingCache;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.FullBlockShapes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Block.class)
public abstract class BlockFullShapeMixin {
    @WrapOperation(method = "isShapeFullBlock", at = @At(value = "INVOKE", target = "Lcom/google/common/cache/LoadingCache;getUnchecked(Ljava/lang/Object;)Ljava/lang/Object;"))
    @SuppressWarnings("unchecked")
    private static Object argentum$lockFreeOnWorkers(LoadingCache<Object, Object> cache, Object shape, Operation<Object> original) {
        if (!FullBlockShapes.onWorker()) {
            return original.call(cache, shape);
        }
        return FullBlockShapes.isFull((LoadingCache<VoxelShape, Boolean>) (LoadingCache<?, ?>) cache, (VoxelShape) shape);
    }
}
