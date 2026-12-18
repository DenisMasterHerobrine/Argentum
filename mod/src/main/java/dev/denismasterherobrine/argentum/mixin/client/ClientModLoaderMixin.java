package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.common.SetupOrder;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.neoforged.neoforge.client.loading.ClientModLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientModLoader.class)
public abstract class ClientModLoaderMixin {
    @Inject(method = "begin", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ReloadableResourceManager;registerReloadListener(Lnet/minecraft/server/packs/resources/PreparableReloadListener;)V",
            ordinal = 0), require = 0)
    private static void argentum$setupExpected(CallbackInfo ci) {
        SetupOrder.expected();
    }

    @WrapMethod(method = "startModLoading", require = 0)
    private static void argentum$setupOver(Executor syncExecutor, Executor parallelExecutor, Operation<Void> original) {
        try {
            original.call(syncExecutor, parallelExecutor);
        } finally {
            SetupOrder.over();
        }
    }
}
