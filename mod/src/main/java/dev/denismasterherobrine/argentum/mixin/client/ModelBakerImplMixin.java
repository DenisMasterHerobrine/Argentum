package dev.denismasterherobrine.argentum.mixin.client;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// ConcurrentHashMap rejects nulls, and vanilla may bake a model to null.
@Mixin(targets = "net.minecraft.client.resources.model.ModelBakery$ModelBakerImpl")
public abstract class ModelBakerImplMixin {
    @Redirect(
            method = /*? if neoforge {*/ "bake(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/resources/model/ModelState;Ljava/util/function/Function;)Lnet/minecraft/client/resources/model/BakedModel;" /*?} else {*/ /*"bake" *//*?}*/,
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object argentum$putIfNotNull(Map<Object, Object> map, Object key, Object value) {
        return value == null ? null : map.put(key, value);
    }
}
