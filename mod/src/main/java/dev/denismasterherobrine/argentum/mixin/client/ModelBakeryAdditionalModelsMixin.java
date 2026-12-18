package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.client.ModelsAhead;
import dev.denismasterherobrine.argentum.common.SetupOrder;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelBakery.class)
public abstract class ModelBakeryAdditionalModelsMixin {
    @Shadow
    @Final
    private Map<ResourceLocation, BlockModel> modelResources;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/ClientHooks;onRegisterAdditionalModels(Ljava/util/Set;)V"), require = 0)
    private void argentum$parseAhead(Set<ModelResourceLocation> additional, Operation<Void> original) {
        SetupOrder.awaitCommonSetup();
        original.call(additional);
        ModelsAhead.start(this.modelResources, additional);
    }

    @WrapOperation(method = "loadBlockModel", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"), require = 0)
    private Object argentum$parsedAhead(Map<?, ?> map, Object key, Operation<Object> original) {
        if (map == this.modelResources) {
            BlockModel model = ModelsAhead.take(key);
            if (model != null) {
                return model;
            }
        }
        return original.call(map, key);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void argentum$parsed(CallbackInfo ci) {
        ModelsAhead.end();
    }
}
