package dev.denismasterherobrine.argentum.mixin.compat;

import dev.denismasterherobrine.argentum.common.FramedBlocksCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "xfacthd.framedblocks.common.data.StateCacheBuilder", remap = false)
public abstract class FramedBlocksStateCacheMixin {
    @Inject(method = "initializeStateCaches", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void argentum$computedOnAllCores(CallbackInfo ci) {
        if (FramedBlocksCompat.initializeStateCaches()) {
            ci.cancel();
        }
    }
}
