package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.BlockStateCaches;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.IdMapper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// When the tags are loaded all caches are filled again; on Fabric those of the mods' blocks for the first time.
@Mixin(Blocks.class)
public abstract class RebuildCacheMixin {
    @WrapOperation(method = "rebuildCache", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/IdMapper;forEach(Ljava/util/function/Consumer;)V"), require = 0)
    private static void argentum$onAllCores(IdMapper<?> states, Consumer<?> init, Operation<Void> original) {
        List<Block> blocks = new ArrayList<>();
        int known = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            blocks.add(block);
            known += block.getStateDefinition().getPossibleStates().size();
        }
        // Only if the map holds exactly the registered blocks' states.
        if (known != states.size() || !BlockStateCaches.initCachesInParallel(blocks)) {
            original.call(states, init);
        }
    }
}
