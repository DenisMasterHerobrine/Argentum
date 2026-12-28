package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.VanillaBlockCaches;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Blocks.class)
public abstract class BlocksMixin {
    // Since 26.3 the loop is in a lambda of the static initialiser.
    @WrapOperation(method = /*? if >=26.3 {*/ /*"/^lambda\\$static\\$\\d+$/" *//*?} else {*/ "<clinit>" /*?}*/, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;initCache()V"))
    private static void argentum$recordCacheInit(BlockState state, Operation<Void> original) {
        if (!VanillaBlockCaches.record(state, original)) {
            original.call(state);
        }
    }
}
