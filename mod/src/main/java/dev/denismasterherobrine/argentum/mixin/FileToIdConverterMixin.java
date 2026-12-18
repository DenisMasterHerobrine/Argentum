package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.ParallelListing;
import java.util.function.Predicate;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(FileToIdConverter.class)
public abstract class FileToIdConverterMixin {
    @Shadow
    @Final
    private String extension;

    @ModifyArg(method = "listMatchingResources", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceManager;listResources(Ljava/lang/String;Ljava/util/function/Predicate;)Ljava/util/Map;"), index = 1)
    private Predicate<ResourceLocation> argentum$filter(Predicate<ResourceLocation> filter) {
        return new ParallelListing.ExtensionFilter(this.extension);
    }

    @ModifyArg(method = "listMatchingResourceStacks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceManager;listResourceStacks(Ljava/lang/String;Ljava/util/function/Predicate;)Ljava/util/Map;"), index = 1)
    private Predicate<ResourceLocation> argentum$stackFilter(Predicate<ResourceLocation> filter) {
        return new ParallelListing.ExtensionFilter(this.extension);
    }
}
