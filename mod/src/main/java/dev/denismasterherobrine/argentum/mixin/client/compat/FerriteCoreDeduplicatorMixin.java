package dev.denismasterherobrine.argentum.mixin.client.compat;

//? if >1.21.1
/*import com.llamalad7.mixinextras.injector.ModifyReturnValue;*/
import com.mojang.datafixers.util.Unit;
import dev.denismasterherobrine.argentum.mixin.client.BakedQuadAccessor;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "malte0811.ferritecore.impl.Deduplicator", remap = false)
public abstract class FerriteCoreDeduplicatorMixin {
    @Unique
    private static final int ARGENTUM_INITIAL_CAPACITY = 1 << 16;

    @Unique
    private static volatile ConcurrentHashMap<VertexKey, int[]> argentum$quads = new ConcurrentHashMap<>(ARGENTUM_INITIAL_CAPACITY);

    /**
     * @author Argentum
     * @reason Lock-free canonicalisation of quad vertex arrays.
     */
    @Overwrite(remap = false)
    public static void deduplicate(BakedQuad quad) {
        ConcurrentHashMap<VertexKey, int[]> quads = argentum$quads;
        int[] vertices = quad.getVertices();
        VertexKey key = new VertexKey(vertices);
        int[] canonical = quads.get(key);
        if (canonical == null) {
            canonical = quads.putIfAbsent(key, vertices);
        }
        if (canonical != null && canonical != vertices) {
            ((BakedQuadAccessor) quad).argentum$setVertices(canonical);
        }
    }

    //? if >1.21.1 {
    /*@ModifyReturnValue(method = "createReloadListener", at = @At("RETURN"), remap = false)
    private static PreparableReloadListener argentum$resetQuadCache(PreparableReloadListener listener) {
        return (barrier, manager, backgroundExecutor, gameExecutor) -> listener.reload(barrier, manager, backgroundExecutor, gameExecutor)
                .thenRunAsync(() -> argentum$quads = new ConcurrentHashMap<>(ARGENTUM_INITIAL_CAPACITY), gameExecutor);
    }
    *///?} else {
    @Inject(method = "registerReloadListener", at = @At("TAIL"), remap = false)
    private static void argentum$registerQuadCacheReset(CallbackInfo ci) {
        ((ReloadableResourceManager) Minecraft.getInstance().getResourceManager()).registerReloadListener(
                (PreparableReloadListener) (barrier, manager, preparationsProfiler, reloadProfiler, backgroundExecutor, gameExecutor) ->
                        barrier.wait(Unit.INSTANCE).thenRunAsync(() -> argentum$quads = new ConcurrentHashMap<>(ARGENTUM_INITIAL_CAPACITY), gameExecutor));
    }
    //?}

    private static final class VertexKey {
        private final int[] data;
        private final int hash;

        VertexKey(int[] data) {
            this.data = data;
            this.hash = Arrays.hashCode(data);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VertexKey other && other.hash == hash && Arrays.equals(other.data, data);
        }
    }
}
