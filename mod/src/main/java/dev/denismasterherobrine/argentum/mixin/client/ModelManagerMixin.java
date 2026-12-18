package dev.denismasterherobrine.argentum.mixin.client;

import com.google.common.collect.Multimap;
import com.google.common.collect.Multimaps;
import dev.denismasterherobrine.argentum.ArgentumConfig;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.StateModelLocations;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ModelResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ModelManager.class)
public abstract class ModelManagerMixin {
    @ModifyVariable(method = "loadModels", at = @At("STORE"), ordinal = 0)
    private Multimap<ModelResourceLocation, Material> argentum$synchronizedMissingTextures(Multimap<ModelResourceLocation, Material> multimap) {
        return Multimaps.synchronizedMultimap(multimap);
    }

    @Inject(method = "loadModels", at = @At("HEAD"))
    private void argentum$loadModelsStart(CallbackInfoReturnable<?> cir) {
        LaunchBridge.mark("models.loadModels.start");
        if (ArgentumConfig.parallelModelBaking()) {
            int states = StateModelLocations.begin();
            LaunchBridge.mark("models.locations.precomputed (" + states + " block states)");
        }
    }

    @Inject(method = "loadModels", at = @At("RETURN"))
    private void argentum$loadModelsEnd(CallbackInfoReturnable<?> cir) {
        int hits = StateModelLocations.end();
        LaunchBridge.mark(ArgentumConfig.parallelModelBaking() ? "models.loadModels.end (" + hits + " precomputed locations used)" : "models.loadModels.end");
    }
}
