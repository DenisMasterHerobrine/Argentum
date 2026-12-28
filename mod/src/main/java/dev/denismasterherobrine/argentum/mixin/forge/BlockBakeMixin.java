package dev.denismasterherobrine.argentum.mixin.forge;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.VanillaBlockCaches;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Forge fills the caches of all blocks here, vanilla's and the mods', between other work that does not look at them.
@Mixin(targets = "net.minecraftforge.registries.GameData$BlockCallbacks", remap = false)
public abstract class BlockBakeMixin {
    @Inject(method = "onBake", at = @At("HEAD"))
    private void argentum$begin(CallbackInfo ci) {
        VanillaBlockCaches.begin();
    }

    @WrapOperation(method = "onBake", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;initCache()V", remap = true))
    private void argentum$later(BlockState state, Operation<Void> original) {
        if (!VanillaBlockCaches.record(state, original)) {
            original.call(state);
        }
    }

    @Inject(method = "onBake", at = @At("RETURN"))
    private void argentum$onAllCores(CallbackInfo ci) {
        VanillaBlockCaches.finish();
    }
}
