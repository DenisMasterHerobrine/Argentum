package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.SharedModelWork;
import java.util.Set;
import net.minecraft.client.resources.model.ModelResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "fuzs.puzzleslib.neoforge.impl.client.event.NeoForgeClientEventInvokers", remap = false)
public abstract class PuzzlesLibTopLevelLocationsMixin {
    @Inject(method = "getTopLevelModelLocations()Ljava/util/Set;", at = @At("HEAD"), cancellable = true, remap = false)
    private static void argentum$reuseTopLevelLocations(CallbackInfoReturnable<Set<ModelResourceLocation>> cir) {
        Set<ModelResourceLocation> known = SharedModelWork.puzzlesTopLevel();
        if (known != null) {
            cir.setReturnValue(known);
        }
    }

    @Inject(method = "getTopLevelModelLocations()Ljava/util/Set;", at = @At("RETURN"), remap = false)
    private static void argentum$rememberTopLevelLocations(CallbackInfoReturnable<Set<ModelResourceLocation>> cir) {
        SharedModelWork.rememberPuzzlesTopLevel(cir.getReturnValue());
    }
}
