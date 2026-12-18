package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.FancyMenuCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "de.keksuccino.fancymenu.util.resource.preload.ResourcePreLoader", remap = false)
public abstract class FancyMenuPreLoaderMixin {
    @Inject(method = "preLoadAll", at = @At("HEAD"), remap = false, require = 0)
    private static void argentum$startAllAtOnce(long waitForCompletedMillis, CallbackInfo ci) {
        FancyMenuCompat.startPreLoading();
    }
}
