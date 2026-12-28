package dev.denismasterherobrine.argentum.mixin.client.fabric;

import dev.denismasterherobrine.argentum.client.ClientStartupHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientTickMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void argentum$ticked(CallbackInfo ci) {
        ClientStartupHooks.tick();
    }
}
