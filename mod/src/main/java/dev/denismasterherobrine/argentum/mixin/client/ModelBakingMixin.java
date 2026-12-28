package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.ArgentumConfig;
import dev.denismasterherobrine.argentum.client.ParallelBaking;
import java.util.Collections;
import java.util.Map;
import java.util.function.BiConsumer;
import net.minecraft.client.resources.model.ModelBakery;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelBakery.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public abstract class ModelBakingMixin {
    @Shadow
    @Final
    @Mutable
    Map bakedCache;

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void argentum$concurrentCache(CallbackInfo ci) {
        this.bakedCache = argentum$forSeveralThreads(this.bakedCache);
    }

    // Not a ConcurrentHashMap: a mod's model may be baked to null.
    @Unique
    private static Map argentum$forSeveralThreads(Map map) {
        return ArgentumConfig.parallelModelBaking() ? Collections.synchronizedMap(map) : map;
    }

    // The maps the baked models are put into, in the order bakeModels makes them.
    @ModifyVariable(method = "bakeModels", at = @At("STORE"), ordinal = 0)
    private Map argentum$synchronizedBlockModels(Map map) {
        return argentum$forSeveralThreads(map);
    }

    @ModifyVariable(method = "bakeModels", at = @At("STORE"), ordinal = 1)
    private Map argentum$synchronizedItemModels(Map map) {
        return argentum$forSeveralThreads(map);
    }

    @ModifyVariable(method = "bakeModels", at = @At("STORE"), ordinal = 2)
    private Map argentum$synchronizedItemProperties(Map map) {
        return argentum$forSeveralThreads(map);
    }

    //? if neoforge {
    // Only NeoForge has standalone models here.
    @ModifyVariable(method = "bakeModels", at = @At("STORE"), ordinal = 3)
    private Map argentum$synchronizedStandaloneModels(Map map) {
        return argentum$forSeveralThreads(map);
    }
    //?}

    @WrapOperation(method = "bakeModels", at = @At(value = "INVOKE", target = "Ljava/util/Map;forEach(Ljava/util/function/BiConsumer;)V"))
    private void argentum$bakeInParallel(Map models, BiConsumer action, Operation<Void> original) {
        ParallelBaking.forEach((Map<Object, Object>) models, (BiConsumer<Object, Object>) action);
    }
}
