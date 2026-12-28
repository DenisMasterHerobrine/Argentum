package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import net.neoforged.neoforge.registries.RegistryManager;
import org.spongepowered.asm.mixin.Mixin;

// Since 26.4 this does what GameData did.
@Mixin(RegistryManager.class)
public abstract class RegistryManagerMixin {
    @WrapMethod(method = "postRegisterEvents")
    private void argentum$boosted(Operation<Void> original) {
        LaunchBridge.mark("registry.events.start");
        LaunchBridge.modsConstructed();
        LaunchBridge.boosted(original::call);
        LaunchBridge.mark("registry.events.end");
    }
}
