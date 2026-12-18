package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.VanillaBlockCaches;
import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Bootstrap.class)
public abstract class BootstrapMixin {
    @WrapOperation(method = "bootStrap", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/FireBlock;bootStrap()V"))
    private static void argentum$vanillaBlockCachesInParallel(Operation<Void> original) {
        VanillaBlockCaches.begin();
        original.call();
        VanillaBlockCaches.finish();
    }
}
