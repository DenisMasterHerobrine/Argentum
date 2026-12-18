package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.client.compat.SharedSoundsAside;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = SoundManager.class, priority = 1500)
public abstract class SoundManagerMixin {
    @Inject(method = "prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)Lnet/minecraft/client/sounds/SoundManager$Preparations;",
            at = @At("HEAD"))
    private void argentum$awaitSharedSounds(CallbackInfoReturnable<?> cir) {
        SharedSoundsAside.await();
    }
}
