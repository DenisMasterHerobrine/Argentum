package dev.denismasterherobrine.argentum.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.common.BlockStateCaches;
import java.util.List;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "malte0811.ferritecore.impl.BlockStateCacheImpl", remap = false)
public abstract class FerriteCoreBlockStateCacheMixin {
    @Shadow(remap = false) @Final private static ThreadLocal<Object> LAST_CACHE;

    @Unique
    private static final Object ARGENTUM$LOCK = new Object();

    @WrapMethod(method = "deduplicateCachePost", remap = false)
    private static void argentum$deferOrSerialize(BlockBehaviour.BlockStateBase state, Operation<Void> original) {
        List<Runnable> deferred = BlockStateCaches.deferredDeduplication();
        if (deferred != null) {
            Object last = LAST_CACHE.get();
            LAST_CACHE.remove();
            deferred.add(() -> {
                synchronized (ARGENTUM$LOCK) {
                    LAST_CACHE.set(last);
                    original.call(state);
                }
            });
            return;
        }
        synchronized (ARGENTUM$LOCK) {
            original.call(state);
        }
    }
}
