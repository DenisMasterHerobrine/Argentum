package dev.denismasterherobrine.argentum.mixin;

import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Registry;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.neoforged.neoforge.registries.NeoForgeRegistryCallbacks$BlockCallbacks")
public abstract class BlockStateIdMapPresizeMixin {
    @Inject(method = "onBake", at = @At("HEAD"), require = 0)
    private void argentum$presizeStateIds(Registry<Block> registry, CallbackInfo ci) {
        int states = 0;
        for (Block block : registry) {
            states += block.getStateDefinition().getPossibleStates().size();
        }
        IdMapperAccessor ids = (IdMapperAccessor) Block.BLOCK_STATE_REGISTRY;
        Reference2IntMap<?> map = ids.argentum$tToId();
        if (map instanceof Reference2IntOpenHashMap<?> open) {
            open.ensureCapacity(states);
        }
        List<?> list = ids.argentum$idToT();
        if (list instanceof ArrayList<?> array) {
            array.ensureCapacity(states);
        }
    }
}
