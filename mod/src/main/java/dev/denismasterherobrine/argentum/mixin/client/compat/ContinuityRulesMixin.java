package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.ContinuityBlockLists;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "me.pepperbell.continuity.client.resource.CtmPropertiesLoader", remap = false)
public abstract class ContinuityRulesMixin {
    @Inject(method = "loadAllWithState", at = @At("HEAD"), remap = false, require = 0)
    private static void argentum$begin(CallbackInfoReturnable<?> cir) {
        ContinuityBlockLists.begin();
    }

    @Inject(method = "loadAllWithState", at = @At("RETURN"), remap = false, require = 0)
    private static void argentum$end(CallbackInfoReturnable<?> cir) {
        ContinuityBlockLists.end();
    }
}
