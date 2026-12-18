package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.client.compat.SharedSoundsAside;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.denismasterherobrine.silicium.compat.extrasounds.SharedSounds", remap = false)
public abstract class SiliciumSharedSoundsMixin {
    @WrapMethod(method = "built()V", remap = false, require = 0)
    private static void argentum$aside(Operation<Void> original) {
        SharedSoundsAside.start(() -> original.call());
    }

    @Inject(method = {"register", "beforeRegistration", "registered"}, at = @At("HEAD"), remap = false, require = 0)
    private static void argentum$await(CallbackInfo ci) {
        SharedSoundsAside.await();
    }
}
