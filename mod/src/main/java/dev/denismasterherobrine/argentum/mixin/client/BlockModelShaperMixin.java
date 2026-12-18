package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.client.StateModelLocations;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockModelShaper.class)
public abstract class BlockModelShaperMixin {
    @Inject(method = "stateToModelLocation(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/client/resources/model/ModelResourceLocation;",
            at = @At("HEAD"), cancellable = true)
    private static void argentum$precomputedLocation(BlockState state, CallbackInfoReturnable<ModelResourceLocation> cir) {
        ModelResourceLocation location = StateModelLocations.lookup(state);
        if (location != null) {
            cir.setReturnValue(location);
        }
    }

    @Inject(method = "stateToModelLocation(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/client/resources/model/ModelResourceLocation;",
            at = @At("HEAD"), cancellable = true)
    private static void argentum$precomputedLocation(ResourceLocation id, BlockState state, CallbackInfoReturnable<ModelResourceLocation> cir) {
        ModelResourceLocation location = StateModelLocations.lookup(id, state);
        if (location != null) {
            cir.setReturnValue(location);
        }
    }
}
