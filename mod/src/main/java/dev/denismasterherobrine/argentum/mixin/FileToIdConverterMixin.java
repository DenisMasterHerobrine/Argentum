package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.ParallelListing;
import net.minecraft.resources.FileToIdConverter;
//? if >=26.3 {
/*import net.minecraft.server.packs.resources.ResourceManager;
*///?} else {
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
//?}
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

    //? if >=26.3 {
    /*@ModifyArg(method = "listMatchingResources", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceManager;listResources(Ljava/lang/String;Lnet/minecraft/server/packs/resources/ResourceManager$Selector;)Ljava/util/Map;"), index = 1)
    private ResourceManager.Selector argentum$filter(ResourceManager.Selector filter) {
        return new ParallelListing.ExtensionFilter(this.extension);
    }

    @ModifyArg(method = "listMatchingResourceStacks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceManager;listResourceStacks(Ljava/lang/String;Lnet/minecraft/server/packs/resources/ResourceManager$Selector;)Ljava/util/Map;"), index = 1)
    private ResourceManager.Selector argentum$stackFilter(ResourceManager.Selector filter) {
        return new ParallelListing.ExtensionFilter(this.extension);
    }
    *///?} else {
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
    //?}
}
