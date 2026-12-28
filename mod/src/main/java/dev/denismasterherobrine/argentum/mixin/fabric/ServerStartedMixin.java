package dev.denismasterherobrine.argentum.mixin.fabric;

import dev.denismasterherobrine.argentum.common.ServerStartup;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Where NeoForge tells mods that the server has started.
@Mixin(MinecraftServer.class)
public abstract class ServerStartedMixin {
    @Inject(method = "runServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;buildServerStatus()Lnet/minecraft/network/protocol/status/ServerStatus;", ordinal = 0))
    private void argentum$started(CallbackInfo ci) {
        ServerStartup.started((MinecraftServer) (Object) this);
    }
}
