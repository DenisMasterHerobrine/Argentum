package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.ParallelBaking;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.ArgentumConfig;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.core.DefaultedRegistry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelBakery.class)
public abstract class ModelBakeryMixin {
    @Shadow @Final @Mutable private Map<ResourceLocation, UnbakedModel> unbakedCache;
    @Shadow @Final @Mutable Map bakedCache;
    @Shadow @Final @Mutable private Map<ModelResourceLocation, UnbakedModel> topLevelModels;
    @Shadow @Final @Mutable private Map<ModelResourceLocation, BakedModel> bakedTopLevelModels;
    @Shadow @Final private Set<ResourceLocation> loadingStack;

    @Shadow
    private void loadItemModelAndDependencies(ResourceLocation location) {
        throw new AssertionError();
    }

    @Inject(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/profiling/ProfilerFiller;push(Ljava/lang/String;)V", ordinal = 0))
    private void argentum$concurrentCaches(CallbackInfo ci) {
        this.unbakedCache = new ConcurrentHashMap<>(4096);
        this.bakedCache = new ConcurrentHashMap<>(4096);
        this.topLevelModels = new ConcurrentHashMap<>(4096);
        this.bakedTopLevelModels = new ConcurrentHashMap<>(4096);
        argentum$verifySkipped.set(0);
        argentum$verifyMismatches.set(0);
        if (ArgentumConfig.sharedModelWorkOnce()) {
            this.argentum$dependenciesLoaded = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        }
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void argentum$constructed(CallbackInfo ci) {
        this.argentum$dependenciesLoaded = null;
        if (LaunchBridge.feature("verify", false) && ArgentumConfig.sharedModelWorkOnce()) {
            LaunchBridge.mark("verify.models.shared_dependencies (" + argentum$verifySkipped.get() + " repeated models, " + argentum$verifyMismatches.get() + " mismatches)");
        }
        LaunchBridge.mark("models.bakery.constructed (" + this.topLevelModels.size() + " top-level, " + this.unbakedCache.size() + " unbaked, caches " + this.bakedCache.getClass().getSimpleName() + ")");
    }

    @Unique
    private Set<UnbakedModel> argentum$dependenciesLoaded;

    @WrapOperation(method = "registerModelAndLoadDependencies", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/resources/model/UnbakedModel;getDependencies()Ljava/util/Collection;"))
    private Collection<ResourceLocation> argentum$loadDependenciesOnce(UnbakedModel model, Operation<Collection<ResourceLocation>> original) {
        Set<UnbakedModel> loaded = this.argentum$dependenciesLoaded;
        if (loaded != null && !loaded.add(model)) {
            if (LaunchBridge.feature("verify", false)) {
                argentum$verifySkipped.incrementAndGet();
                for (ResourceLocation dependency : original.call(model)) {
                    if (!this.unbakedCache.containsKey(dependency)) {
                        argentum$verifyMismatches.incrementAndGet();
                    }
                }
            }
            return List.of();
        }
        return original.call(model);
    }

    // Static: instance field initialisers are not placed reliably in this constructor.
    @Unique
    private static final AtomicInteger argentum$verifySkipped = new AtomicInteger();
    @Unique
    private static final AtomicInteger argentum$verifyMismatches = new AtomicInteger();

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/Collection;forEach(Ljava/util/function/Consumer;)V"))
    private void argentum$resolveParentsOnce(Collection<UnbakedModel> models, Consumer<UnbakedModel> action, Operation<Void> original) {
        if (!ArgentumConfig.sharedModelWorkOnce()) {
            original.call(models, action);
            return;
        }
        Set<UnbakedModel> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<UnbakedModel> distinct = new ArrayList<>();
        for (UnbakedModel model : models) {
            if (seen.add(model)) {
                distinct.add(model);
            }
        }
        original.call(distinct, action);
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/DefaultedRegistry;keySet()Ljava/util/Set;"))
    private Set<ResourceLocation> argentum$loadItemsInParallel(DefaultedRegistry<Item> registry) {
        if (!ArgentumConfig.parallelModelLoading()) {
            return registry.keySet();
        }
        List<ResourceLocation> keys = new ArrayList<>(registry.keySet());
        LaunchBridge.mark("models.items.start (parallel, " + keys.size() + " items)");
        ParallelBaking.run(keys, this::loadItemModelAndDependencies);
        LaunchBridge.mark("models.items.end");
        return Set.of();
    }

    @Redirect(method = "bakeModels", at = @At(value = "INVOKE", target = "Ljava/util/Map;forEach(Ljava/util/function/BiConsumer;)V"))
    private void argentum$bakeInParallel(Map<ModelResourceLocation, UnbakedModel> models, BiConsumer<ModelResourceLocation, UnbakedModel> action) {
        ParallelBaking.forEach(models, action);
    }

    @Unique
    private static final UnbakedModel ARGENTUM_NULL_MODEL = new UnbakedModel() {
        @Override public java.util.Collection<ResourceLocation> getDependencies() { return java.util.List.of(); }
        @Override public void resolveParents(java.util.function.Function<ResourceLocation, UnbakedModel> resolver) {}
        @Override public BakedModel bake(net.minecraft.client.resources.model.ModelBaker baker, java.util.function.Function<net.minecraft.client.resources.model.Material, net.minecraft.client.renderer.texture.TextureAtlasSprite> spriteGetter, net.minecraft.client.resources.model.ModelState state) { return null; }
    };

    @Redirect(method = "getModel", at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object argentum$putNullable(Map<Object, Object> map, Object key, Object value) {
        Object previous = map.putIfAbsent(key, value == null ? ARGENTUM_NULL_MODEL : value);
        return previous == ARGENTUM_NULL_MODEL ? null : previous;
    }

    @Redirect(method = "getModel", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object argentum$getNullable(Map<Object, Object> map, Object key) {
        Object value = map.get(key);
        return value == ARGENTUM_NULL_MODEL ? null : value;
    }

    @Redirect(method = "getModel", at = @At(value = "INVOKE", target = "Ljava/util/Map;getOrDefault(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object argentum$getOrDefaultNullable(Map<Object, Object> map, Object key, Object def) {
        Object value = map.getOrDefault(key, def);
        return value == ARGENTUM_NULL_MODEL ? null : value;
    }

    @WrapMethod(method = "getModel")
    private UnbakedModel argentum$threadSafeGetModel(ResourceLocation location, Operation<UnbakedModel> original) {
        UnbakedModel cached = this.unbakedCache.get(location);
        if (cached != null) {
            return cached == ARGENTUM_NULL_MODEL ? null : cached;
        }
        synchronized (this.loadingStack) {
            return original.call(location);
        }
    }
}
