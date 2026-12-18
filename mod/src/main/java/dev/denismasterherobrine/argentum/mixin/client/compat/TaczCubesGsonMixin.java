package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.tacz.guns.client.resource.pojo.model.CubesItem$Deserializer", remap = false)
public abstract class TaczCubesGsonMixin {
    @Unique
    private static volatile Gson argentum$exposeOnly;
    @Unique
    private static volatile Gson argentum$plain;

    @WrapOperation(method = "deserialize(Lcom/google/gson/JsonElement;Ljava/lang/reflect/Type;Lcom/google/gson/JsonDeserializationContext;)Lcom/tacz/guns/client/resource/pojo/model/CubesItem;",
            at = @At(value = "INVOKE", target = "Lcom/google/gson/GsonBuilder;create()Lcom/google/gson/Gson;"), remap = false, require = 0)
    private Gson argentum$reuseExposeOnlyGson(GsonBuilder builder, Operation<Gson> original) {
        Gson gson = argentum$exposeOnly;
        if (gson == null) {
            gson = original.call(builder);
            argentum$exposeOnly = gson;
        }
        return gson;
    }

    @WrapOperation(method = "deserialize(Lcom/google/gson/JsonElement;Ljava/lang/reflect/Type;Lcom/google/gson/JsonDeserializationContext;)Lcom/tacz/guns/client/resource/pojo/model/CubesItem;",
            at = @At(value = "NEW", target = "()Lcom/google/gson/Gson;"), remap = false, require = 0)
    private Gson argentum$reusePlainGson(Operation<Gson> original) {
        Gson gson = argentum$plain;
        if (gson == null) {
            gson = original.call();
            argentum$plain = gson;
        }
        return gson;
    }
}
