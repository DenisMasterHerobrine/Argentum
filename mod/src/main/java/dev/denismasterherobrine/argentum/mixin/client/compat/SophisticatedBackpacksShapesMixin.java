package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.SophisticatedBackpacksCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.p3pp3rf1y.sophisticatedbackpacks.client.render.ClientBackpackShapeProvider", remap = false)
public abstract class SophisticatedBackpacksShapesMixin {
    @Inject(method = "rebuildShapes", at = @At("HEAD"), remap = false)
    private void argentum$warmShapeCaches(CallbackInfo ci) {
        SophisticatedBackpacksCompat.warmShapeCaches();
    }
}
