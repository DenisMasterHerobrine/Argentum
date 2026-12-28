package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.ParallelBootstrap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.main.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Main.class)
public abstract class ClientMainMixin {
    @org.spongepowered.asm.mixin.injection.Inject(method = "main", at = @At("HEAD"), require = 0)
    private static void argentum$audit(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        dev.denismasterherobrine.argentum.common.MixinAudit.runIfAsked();
    }

    //? if >=1.20.5 {
    @WrapOperation(method = "main", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/datafix/DataFixers;optimize(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"), require = 0)
    private static CompletableFuture<?> argentum$buildDataFixersBeside(Set<?> types, Operation<CompletableFuture<?>> original) {
        return ParallelBootstrap.dataFixers(() -> original.call(types));
    }
    //?}

    @WrapOperation(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/CrashReport;preload()V"), require = 0)
    private static void argentum$preloadCrashReportBeside(Operation<Void> original) {
        //? if <1.20.5 {
        /*// Built when their class is first used, after this.
        ParallelBootstrap.dataFixersAhead(net.minecraft.util.datafix.DataFixers::getDataFixer);
        *///?}
        ParallelBootstrap.crashReportPreload(() -> original.call());
    }
}
