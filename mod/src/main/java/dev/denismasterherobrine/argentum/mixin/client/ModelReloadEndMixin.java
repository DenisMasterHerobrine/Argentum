package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.client.compat.SharedModelWork;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ModelManager.class)
public abstract class ModelReloadEndMixin {
    @Inject(method = "reload", at = @At("HEAD"), require = 0)
    private void argentum$forgetPreviousReload(CallbackInfoReturnable<?> cir) {
        SharedModelWork.reloadStarts();
    }

    @Inject(method = "apply", at = @At("RETURN"), require = 0)
    private void argentum$forgetAppliedReload(CallbackInfo ci) {
        SharedModelWork.reloadApplied();
    }
}
