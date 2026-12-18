package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.argentum.client.compat.ContinuityEmissives;
import java.util.Map;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpriteSourceList.class)
public abstract class ContinuityEmissivesMixin {
    @Inject(method = "list", at = @At(value = "INVOKE", target = "Ljava/util/List;forEach(Ljava/util/function/Consumer;)V", shift = At.Shift.AFTER), require = 0)
    private void argentum$askAhead(ResourceManager manager, CallbackInfoReturnable<?> cir, @Local Map<ResourceLocation, SpriteSource.SpriteSupplier> sprites) {
        ContinuityEmissives.askAhead(manager, sprites);
    }

    @Inject(method = "list", at = @At("RETURN"), require = 0)
    private void argentum$end(CallbackInfoReturnable<?> cir) {
        ContinuityEmissives.end();
    }
}
