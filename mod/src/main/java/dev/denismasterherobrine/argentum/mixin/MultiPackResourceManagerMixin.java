package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.argentum.common.ParallelListing;
import java.util.Collection;
import java.util.List;
import java.util.Map;
//? if <26.3
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
//? if >=26.3
/*import net.minecraft.server.packs.resources.ResourceManager;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MultiPackResourceManager.class)
public abstract class MultiPackResourceManagerMixin {
    @WrapOperation(method = "listResources", at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"))
    private Collection<FallbackResourceManager> argentum$listOnAllCores(Map<String, FallbackResourceManager> managers,
                                                                        Operation<Collection<FallbackResourceManager>> original,
                                                                        @Local(argsOnly = true) String path,
                                                                        @Local(argsOnly = true) /*? if >=26.3 {*/ /*ResourceManager.Selector *//*?} else {*/ Predicate<ResourceLocation> /*?}*/ filter,
                                                                        @Local Map<ResourceLocation, Resource> map) {
        Collection<FallbackResourceManager> all = original.call(managers);
        return ParallelListing.fill(map, all, m -> m.listResources(path, filter), filter) ? List.of() : all;
    }

    @WrapOperation(method = "listResourceStacks", at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"))
    private Collection<FallbackResourceManager> argentum$listStacksOnAllCores(Map<String, FallbackResourceManager> managers,
                                                                              Operation<Collection<FallbackResourceManager>> original,
                                                                              @Local(argsOnly = true) String path,
                                                                              @Local(argsOnly = true) /*? if >=26.3 {*/ /*ResourceManager.Selector *//*?} else {*/ Predicate<ResourceLocation> /*?}*/ filter,
                                                                              @Local Map<ResourceLocation, List<Resource>> map) {
        Collection<FallbackResourceManager> all = original.call(managers);
        return ParallelListing.fill(map, all, m -> m.listResourceStacks(path, filter), filter) ? List.of() : all;
    }
}
