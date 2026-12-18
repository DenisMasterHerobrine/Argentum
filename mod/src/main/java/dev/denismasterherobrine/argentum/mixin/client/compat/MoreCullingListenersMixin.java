package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.MoreCullingCompat;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ReloadableResourceManager.class)
public abstract class MoreCullingListenersMixin {
    @ModifyVariable(method = "registerReloadListener", at = @At("HEAD"), argsOnly = true)
    private PreparableReloadListener argentum$parallelMoreCulling(PreparableReloadListener listener) {
        return MoreCullingCompat.wrap(listener);
    }
}
