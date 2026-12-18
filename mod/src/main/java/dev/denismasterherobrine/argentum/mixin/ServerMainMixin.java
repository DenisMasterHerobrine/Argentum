package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.ParallelBootstrap;
import net.minecraft.server.Main;
import net.minecraft.util.datafix.DataFixers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Main.class)
public abstract class ServerMainMixin {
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
