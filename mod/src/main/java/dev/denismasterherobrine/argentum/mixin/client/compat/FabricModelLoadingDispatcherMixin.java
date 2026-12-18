package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.client.ThreadLocalObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.model.loading.ModelLoadingEventDispatcher", remap = false)
public abstract class FabricModelLoadingDispatcherMixin {
    @Shadow(remap = false) @Final @Mutable private ObjectArrayList<Object> modelResolverContextStack;
    @Shadow(remap = false) @Final @Mutable private ObjectArrayList<Object> onLoadModifierContextStack;
    @Shadow(remap = false) @Final @Mutable private ObjectArrayList<Object> beforeBakeModifierContextStack;
    @Shadow(remap = false) @Final @Mutable private ObjectArrayList<Object> afterBakeModifierContextStack;

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void argentum$perThreadContextPools(CallbackInfo ci) {
        this.modelResolverContextStack = new ThreadLocalObjectArrayList<>();
        this.onLoadModifierContextStack = new ThreadLocalObjectArrayList<>();
        this.beforeBakeModifierContextStack = new ThreadLocalObjectArrayList<>();
        this.afterBakeModifierContextStack = new ThreadLocalObjectArrayList<>();
    }

    @WrapMethod(method = "loadBlockStateModels", remap = false)
    private boolean argentum$serializedBlockStateResolution(ResourceLocation id, StateDefinition<Block, BlockState> definition, Operation<Boolean> original) {
        synchronized (this) {
            return original.call(id, definition);
        }
    }
}
