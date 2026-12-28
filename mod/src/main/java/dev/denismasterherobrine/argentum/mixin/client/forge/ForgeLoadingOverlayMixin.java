package dev.denismasterherobrine.argentum.mixin.client.forge;

import dev.denismasterherobrine.argentum.client.StartupOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.client.loading.ForgeLoadingOverlay;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ForgeLoadingOverlay.class)
public abstract class ForgeLoadingOverlayMixin {
    @Shadow(remap = false)
    private long fadeOutStart;

    @Inject(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraftforge/client/loading/ForgeLoadingOverlay;fadeOutStart:J",
            opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER, remap = false))
    private void argentum$skipFade(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        this.fadeOutStart = StartupOverlay.fadeOutStart(this.fadeOutStart);
    }
}
