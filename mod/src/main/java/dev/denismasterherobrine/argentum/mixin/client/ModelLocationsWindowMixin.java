package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.ArgentumConfig;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.StateModelLocations;
import dev.denismasterherobrine.argentum.client.compat.SharedModelWork;
import dev.denismasterherobrine.argentum.common.SetupOrder;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ModelManager.class)
public abstract class ModelLocationsWindowMixin {
    @Inject(method = "loadModels", at = @At("HEAD"))
    private void argentum$locationsStart(CallbackInfoReturnable<?> cir) {
        SetupOrder.awaitSidedSetup();
        if (ArgentumConfig.parallelModelLoading() && SharedModelWork.locationsOfAllStatesWanted()) {
            int states = StateModelLocations.begin();
            LaunchBridge.mark("models.locations.precomputed (" + states + " block states, dynamic resources)");
        }
    }

    @Inject(method = "loadModels", at = @At("RETURN"))
    private void argentum$locationsEnd(CallbackInfoReturnable<?> cir) {
        int hits = StateModelLocations.end();
        if (ArgentumConfig.parallelModelLoading() && SharedModelWork.locationsOfAllStatesWanted()) {
            LaunchBridge.mark("models.locations.end (" + hits + " precomputed locations used)");
        }
    }
}
