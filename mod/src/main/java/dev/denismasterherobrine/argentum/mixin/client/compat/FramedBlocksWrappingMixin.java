package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.argentum.client.compat.FramedBlocksModels;
import java.util.Map;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "xfacthd.framedblocks.client.modelwrapping.ModelWrappingManager", remap = false)
public abstract class FramedBlocksWrappingMixin {
    @Inject(method = "handleAll", at = @At("HEAD"), remap = false, require = 0)
    private static void argentum$begin(CallbackInfo ci) {
        FramedBlocksModels.begin();
    }

    @Inject(method = "handleAll", at = @At("RETURN"), remap = false, require = 0)
    private static void argentum$end(CallbackInfo ci) {
        FramedBlocksModels.end();
    }

    @WrapOperation(method = "handleAll", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"),
            remap = false, require = 0)
    private static Object argentum$onlyUsedModels(Map<?, ?> models, Object location, Operation<Object> original, @Local BlockState state) {
        return FramedBlocksModels.baseModelUnused(state) ? null : original.call(models, location);
    }
}
