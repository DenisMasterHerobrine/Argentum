package dev.denismasterherobrine.argentum.mixin.compat;

import com.google.gson.JsonObject;
import dev.denismasterherobrine.argentum.common.ExtraSoundsCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.arbor.extrasoundsnext.mapping.SoundPackLoader$CacheData", remap = false)
public abstract class ExtraSoundsCacheMixin {
    @Shadow(remap = false)
    @Final
    private CharSequence json;

    @Inject(method = "asJsonObject", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void argentum$parsedAhead(CallbackInfoReturnable<JsonObject> cir) {
        JsonObject parsed = ExtraSoundsCache.take(this.json);
        if (parsed != null) {
            cir.setReturnValue(parsed);
        }
    }
}
