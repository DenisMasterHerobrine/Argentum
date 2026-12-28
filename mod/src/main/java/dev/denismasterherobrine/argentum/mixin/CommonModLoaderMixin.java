package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.LaunchBridge;
//? if 1.21.1
import dev.denismasterherobrine.argentum.common.SetupOrder;
import net.neoforged.neoforge.internal.CommonModLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CommonModLoader.class)
public abstract class CommonModLoaderMixin {
    private static final String DISPATCH = "Lnet/neoforged/fml/ModLoader;dispatchParallelEvent(Ljava/lang/String;Ljava/util/concurrent/Executor;"
            + "Ljava/util/concurrent/Executor;Ljava/lang/Runnable;Ljava/util/function/BiFunction;)V";

    @Inject(method = "begin", at = @At("HEAD"))
    private static void argentum$orderDependents(CallbackInfo ci) {
        LaunchBridge.orderDependents();
    }

    @Inject(method = "load", at = @At(value = "INVOKE", target = DISPATCH, ordinal = 0, shift = At.Shift.AFTER), require = 0)
    private static void argentum$commonSetupDone(CallbackInfo ci) {
        //? if 1.21.1 {
        SetupOrder.commonSetupDone();
        //?} else {
        /*LaunchBridge.mark("mods.common_setup.done");
        *///?}
    }

    @Inject(method = "load", at = @At(value = "INVOKE", target = DISPATCH, ordinal = 1, shift = At.Shift.AFTER), require = 0)
    private static void argentum$sidedSetupDone(CallbackInfo ci) {
        //? if 1.21.1 {
        SetupOrder.sidedSetupDone();
        //?} else {
        /*LaunchBridge.mark("mods.sided_setup.done");
        *///?}
    }
}
