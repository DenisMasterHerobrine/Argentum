package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.client.MipLevels;
import java.util.Collection;
import java.util.function.Consumer;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SpriteLoader.class)
public abstract class SpriteLoaderMixin {
    @WrapOperation(method = /*? if fabric && <26.1 {*/ /*"method_45840" *//*?} else if forge {*/ /*"m_246625_", remap = false *//*?} else {*/ "/^lambda\\$stitch\\$\\d+$/" /*?}*/, at = @At(value = "INVOKE", target = "Ljava/util/Collection;forEach(Ljava/util/function/Consumer;)V"), require = 0)
    private static void argentum$onAllCores(Collection<TextureAtlasSprite> sprites, Consumer<TextureAtlasSprite> makeLevels, Operation<Void> original) {
        if (!MipLevels.onAllCores(sprites, makeLevels)) {
            original.call(sprites, makeLevels);
        }
    }
}
