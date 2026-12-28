package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.LaunchBridge;
//? if 1.21.1
import dev.denismasterherobrine.argentum.common.FramedBlocksCompat;
import net.neoforged.neoforge.registries.GameData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GameData.class, remap = false)
public abstract class GameDataMixin {
    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "postRegisterEvents")
    private static void argentum$boosted(com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        LaunchBridge.boosted(original::call);
    }

    @Inject(method = "postRegisterEvents", at = @At("HEAD"))
    private static void argentum$registerStart(CallbackInfo ci) {
        LaunchBridge.mark("registry.events.start");
        LaunchBridge.modsConstructed();
    }

    @Inject(method = "postRegisterEvents", at = @At("RETURN"))
    private static void argentum$registerEnd(CallbackInfo ci) {
        LaunchBridge.mark("registry.events.end");
    }

    @Inject(method = "freezeData", at = @At("HEAD"))
    private static void argentum$freezeStart(CallbackInfo ci) {
        LaunchBridge.mark("registry.freeze.start");
    }

    @Inject(method = "freezeData", at = @At("RETURN"))
    private static void argentum$freezeEnd(CallbackInfo ci) {
        LaunchBridge.mark("registry.freeze.end");
        //? if 1.21.1 {
        FramedBlocksCompat.startAhead();
        if (net.neoforged.fml.loading.FMLEnvironment.dist == net.neoforged.api.distmarker.Dist.CLIENT) {
            dev.denismasterherobrine.argentum.client.compat.SharedModelWork.startAhead();
        }
        //?}
    }
}
