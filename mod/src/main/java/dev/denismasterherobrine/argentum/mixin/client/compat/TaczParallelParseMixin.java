package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.google.gson.JsonElement;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.CapturedFailure;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinTask;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.tacz.guns.resource.manager.JsonDataManager", remap = false)
public abstract class TaczParallelParseMixin {
    @Unique
    private static final Object argentum$NOTHING = new Object();
    @Unique
    private Map<JsonElement, Object> argentum$parsed;

    @Shadow(remap = false)
    protected abstract Object parseJson(JsonElement json);

    @Inject(method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("HEAD"), remap = false, require = 0)
    private void argentum$parseAllFirst(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler, CallbackInfo ci) {
        this.argentum$parsed = null;
        if (files == null || files.size() < 16 || !LaunchBridge.feature("mod_runtime_fixes", true)) {
            return;
        }
        List<JsonElement> jsons = new ArrayList<>(files.values());
        Object[] results = new Object[jsons.size()];
        List<ForkJoinTask<?>> tasks = new ArrayList<>(jsons.size());
        for (int i = 0; i < jsons.size(); i++) {
            int index = i;
            tasks.add(ParallelWork.pool().submit(() -> {
                try {
                    Object value = parseJson(jsons.get(index));
                    results[index] = value == null ? argentum$NOTHING : value;
                } catch (Throwable t) {
                    results[index] = new CapturedFailure(t);
                }
            }));
        }
        for (ForkJoinTask<?> task : tasks) {
            task.join();
        }
        Map<JsonElement, Object> parsed = new IdentityHashMap<>(jsons.size() * 2);
        for (int i = 0; i < results.length; i++) {
            if (results[i] != null) {
                parsed.put(jsons.get(i), results[i]);
            }
        }
        this.argentum$parsed = parsed;
    }

    @Inject(method = "parseJson(Lcom/google/gson/JsonElement;)Ljava/lang/Object;", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void argentum$takeParsed(JsonElement json, CallbackInfoReturnable<Object> cir) {
        Map<JsonElement, Object> parsed = this.argentum$parsed;
        Object result = parsed == null ? null : parsed.remove(json);
        if (result == null) {
            return;
        }
        if (result instanceof CapturedFailure failure) {
            throw failure.rethrow();
        }
        cir.setReturnValue(result == argentum$NOTHING ? null : result);
    }

    @Inject(method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("RETURN"), remap = false, require = 0)
    private void argentum$forgetParsed(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler, CallbackInfo ci) {
        this.argentum$parsed = null;
    }
}
