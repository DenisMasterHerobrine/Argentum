package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.compat.ResourcefulLibCompat;
import java.util.Map;
import java.util.function.BiConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.teamresourceful.resourcefullib.client.highlights.HighlightHandler", remap = false)
public abstract class ResourcefulLibHighlightsMixin {
    @WrapOperation(method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;forEach(Ljava/util/function/BiConsumer;)V", ordinal = 2), remap = false)
    private void argentum$decodeInParallel(Map<?, ?> files, BiConsumer<?, ?> action, Operation<Void> original) {
        @SuppressWarnings("unchecked")
        Map<net.minecraft.resources.ResourceLocation, com.google.gson.JsonElement> typed = (Map<net.minecraft.resources.ResourceLocation, com.google.gson.JsonElement>) files;
        ResourcefulLibCompat.begin(typed);
        try {
            original.call(files, action);
        } finally {
            ResourcefulLibCompat.end();
        }
    }

    @WrapOperation(method = "lambda$apply$3", at = @At(value = "INVOKE",
            target = "Lcom/mojang/serialization/Codec;parse(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"), remap = false)
    private static DataResult<?> argentum$preDecoded(Codec<?> codec, DynamicOps<?> ops, Object input, Operation<DataResult<?>> original) {
        DataResult<?> result = ResourcefulLibCompat.decoded(ops, input);
        if (result == null) {
            return original.call(codec, ops, input);
        }
        if (LaunchBridge.feature("verify", false)) {
            ResourcefulLibCompat.verify(input, result, original.call(codec, ops, input));
        }
        return result;
    }
}
