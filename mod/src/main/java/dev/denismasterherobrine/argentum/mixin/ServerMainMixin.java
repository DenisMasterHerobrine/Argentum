package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.MixinAudit;
import dev.denismasterherobrine.argentum.common.ParallelBootstrap;
import net.minecraft.server.Main;
import net.minecraft.util.datafix.DataFixers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
public abstract class ServerMainMixin {
    @Inject(method = "main", at = @At("HEAD"), require = 0)
    private static void argentum$audit(CallbackInfo ci) {
        MixinAudit.runIfAsked();
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/CrashReport;preload()V"), require = 0)
    private static void argentum$preloadCrashReportBeside(Operation<Void> original) {
        ParallelBootstrap.crashReportPreload(() -> original.call());
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/Bootstrap;bootStrap()V"), require = 0)
    private static void argentum$buildDataFixersBeside(Operation<Void> original) {
        ParallelBootstrap.dataFixersAhead(DataFixers::getDataFixer);
        original.call();
    }
}
