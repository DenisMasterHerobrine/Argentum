package dev.denismasterherobrine.argentum.mixin.fabric;

import dev.denismasterherobrine.argentum.LaunchBridge;
import net.minecraft.server.WorldLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// The first thing a server does once all mods are initialized. The client's is its first resource reload: see ReloadableResourceManagerMixin.
@Mixin(WorldLoader.class)
public abstract class ModsReadyMixin {
    @Inject(method = "load", at = @At("HEAD"), require = 0)
    private static void argentum$modsReady(CallbackInfoReturnable<?> cir) {
        LaunchBridge.modsConstructed();
    }
}
