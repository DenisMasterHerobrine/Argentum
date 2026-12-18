package dev.denismasterherobrine.argentum.mixin.compat;

import dev.denismasterherobrine.argentum.common.TaczGunPackCopy;
import java.net.URI;
import java.nio.file.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.tacz.guns.util.GetJarResources", remap = false)
public abstract class TaczGunPackCopyMixin {
    @Inject(method = "copyFolder(Ljava/net/URI;Ljava/nio/file/Path;)V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void argentum$skipUnchangedCopy(URI source, Path destination, CallbackInfo ci) {
        if (TaczGunPackCopy.unchanged(source, destination)) {
            ci.cancel();
        }
    }

    @Inject(method = "copyFolder(Ljava/net/URI;Ljava/nio/file/Path;)V", at = @At("RETURN"), remap = false, require = 0)
    private static void argentum$rememberCopy(URI source, Path destination, CallbackInfo ci) {
        TaczGunPackCopy.remember(source, destination);
    }
}
