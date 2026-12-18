package dev.denismasterherobrine.argentum.mixin.compat;

import dev.denismasterherobrine.argentum.common.BallistixCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "ballistix.Ballistix", remap = false)
public abstract class BallistixCacheWarmUpMixin {
    @Inject(method = "cacheBlast", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void argentum$skipWarmUpWithoutCache(CallbackInfo ci) {
        if (BallistixCompat.skipCacheWarmUp()) {
            ci.cancel();
        }
    }
}
