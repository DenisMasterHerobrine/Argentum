package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.client.compat.DragonLibCompat;
import java.util.Map;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "de.mrjulsen.mcdragonlib.neoforge.client.ClientEvents", remap = false)
public abstract class DragonLibModelPassMixin {
    @WrapOperation(method = "onModifyBakingResult", at = @At(value = "INVOKE", target = "Ljava/util/Map;entrySet()Ljava/util/Set;", ordinal = 0),
            remap = false, require = 0)
    private static Set<?> argentum$skipIdleModelPass(Map<?, ?> models, Operation<Set<?>> original) {
        return DragonLibCompat.modelPassIdle() ? Set.of() : original.call(models);
    }
}
