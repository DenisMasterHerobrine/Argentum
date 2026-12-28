package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.client.ParallelBaking;
//? if 1.21.1 {
import dev.denismasterherobrine.argentum.client.ThreadLocalObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.function.Function;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.Material;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import net.minecraft.client.renderer.block.model.UnbakedBlockStateModel;
*///?}
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.model.ModelState;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

// The methods here are the ones FabricModelLoading looks for.
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.model.loading.ModelLoadingEventDispatcher", remap = false)
public abstract class FabricModelLoadingDispatcherMixin {
    //? if 1.21.1 {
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
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(id, definition);
        }
    }
    //?}

    //? if 1.21.1 && fabric {
    /*@WrapMethod(method = "modifyModelOnLoad", remap = false)
    private UnbakedModel argentum$onLoad(UnbakedModel model, ResourceLocation id, ModelResourceLocation topLevelId, Operation<UnbakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, topLevelId);
        }
    }

    @WrapMethod(method = "modifyModelBeforeBake", remap = false)
    private UnbakedModel argentum$beforeBake(UnbakedModel model, ResourceLocation id, ModelResourceLocation topLevelId, Function<Material, TextureAtlasSprite> textures,
                                             ModelState state, ModelBaker baker, Operation<UnbakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, topLevelId, textures, state, baker);
        }
    }

    @WrapMethod(method = "modifyModelAfterBake", remap = false)
    private BakedModel argentum$afterBake(BakedModel model, ResourceLocation id, ModelResourceLocation topLevelId, UnbakedModel source,
                                          Function<Material, TextureAtlasSprite> textures, ModelState state, ModelBaker baker, Operation<BakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, topLevelId, source, textures, state, baker);
        }
    }
    *///?}

    // One context object for all calls there.
    //? if 1.21.4 {
    /*@WrapMethod(method = "modifyModelBeforeBake", remap = false)
    private UnbakedModel argentum$beforeBake(UnbakedModel model, ResourceLocation id, ModelState state, ModelBaker baker, Operation<UnbakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, state, baker);
        }
    }

    @WrapMethod(method = "modifyModelAfterBake", remap = false)
    private BakedModel argentum$afterBake(BakedModel model, ResourceLocation id, UnbakedModel source, ModelState state, ModelBaker baker, Operation<BakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, source, state, baker);
        }
    }

    @WrapMethod(method = "modifyBlockModelBeforeBake", remap = false)
    private UnbakedBlockStateModel argentum$beforeBakeBlock(UnbakedBlockStateModel model, ModelResourceLocation id, ModelBaker baker, Operation<UnbakedBlockStateModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, baker);
        }
    }

    @WrapMethod(method = "modifyBlockModelAfterBake", remap = false)
    private BakedModel argentum$afterBakeBlock(BakedModel model, ModelResourceLocation id, UnbakedBlockStateModel source, ModelBaker baker, Operation<BakedModel> original) {
        synchronized (ParallelBaking.ONE_AT_A_TIME) {
            return original.call(model, id, source, baker);
        }
    }
    *///?}
}
