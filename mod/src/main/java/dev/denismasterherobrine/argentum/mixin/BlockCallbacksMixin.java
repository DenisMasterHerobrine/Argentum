package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.BlockStateCaches;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.neoforged.neoforge.registries.NeoForgeRegistryCallbacks$BlockCallbacks")
public abstract class BlockCallbacksMixin {
    @Shadow @Final private Set<Block> addedBlocks;

    @Inject(method = "onBake", at = @At("HEAD"))
    private void argentum$initCachesInParallel(Registry<Block> registry, CallbackInfo ci) {
        if (BlockStateCaches.initCachesInParallel(this.addedBlocks)) {
            //? if 1.21.1 {
            for (Block block : this.addedBlocks) {
                block.getLootTable();
            }
            //?}
            this.addedBlocks.clear();
        }
    }
}
