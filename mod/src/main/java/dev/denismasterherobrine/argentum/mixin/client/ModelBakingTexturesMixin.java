package dev.denismasterherobrine.argentum.mixin.client;

import com.google.common.collect.Multimap;
import com.google.common.collect.Multimaps;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ModelManager.class)
public abstract class ModelBakingTexturesMixin {
    // Missing textures and references are collected while the models are baked.
    @ModifyVariable(method = "loadModels", at = @At("STORE"), ordinal = 0)
    private static Multimap<String, ?> argentum$synchronizedTextures(Multimap<String, ?> multimap) {
        return Multimaps.synchronizedMultimap(multimap);
    }

    @ModifyVariable(method = "loadModels", at = @At("STORE"), ordinal = 1)
    private static Multimap<String, ?> argentum$synchronizedReferences(Multimap<String, ?> multimap) {
        return Multimaps.synchronizedMultimap(multimap);
    }
}
