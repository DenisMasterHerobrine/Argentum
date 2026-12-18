package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Bootstrap.class)
public abstract class BootstrapThreadMixin {
    @WrapMethod(method = "bootStrap")
    private static void argentum$boosted(Operation<Void> original) {
        LaunchBridge.boosted(original::call);
    }
}
