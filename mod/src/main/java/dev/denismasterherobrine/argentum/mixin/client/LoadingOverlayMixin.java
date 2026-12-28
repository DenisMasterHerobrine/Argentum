package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.client.StartupOverlay;
//? if <=1.21.4
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LoadingOverlay;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LoadingOverlay.class)
public abstract class LoadingOverlayMixin {
    //? if >1.21.4 {
    /*@Shadow
    protected long fadeOutStart;
    *///?} else {
    @Shadow
    private long fadeOutStart;
    //?}

    @Inject(method = /*? if >1.21.4 {*/ /*"tick" *//*?} else {*/ "render" /*?}*/, at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/screens/LoadingOverlay;fadeOutStart:J",
            opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
    //? if >1.21.4 {
    /*private void argentum$skipStartupFade(CallbackInfo ci) {
    *///?} else {
    private void argentum$skipStartupFade(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
    //?}
        this.fadeOutStart = StartupOverlay.fadeOutStart(this.fadeOutStart);
    }
}
