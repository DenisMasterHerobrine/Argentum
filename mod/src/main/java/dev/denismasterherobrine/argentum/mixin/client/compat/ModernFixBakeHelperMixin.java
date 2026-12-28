package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.SharedModelWork;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = {
        "org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper",
        "org.embeddedt.modernfix.forge.dynresources.ModelBakeEventHelper_NeoForge" // since 5.29
}, remap = false)
public abstract class ModernFixBakeHelperMixin {
    @Shadow(remap = false)
    @Final
    @Mutable
    private Set<ModelResourceLocation> topLevelModelLocations;
    @Shadow(remap = false)
    @Final
    private Set<String> namespacesWithModels;

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/Set;forEach(Ljava/util/function/Consumer;)V", ordinal = 0), remap = false)
    private void argentum$blocks(Set<?> blocks, Consumer<Object> action) {
        ObjectLinkedOpenHashSet<ModelResourceLocation> known = SharedModelWork.registryLocations(this.namespacesWithModels);
        if (known != null) {
            this.topLevelModelLocations = known;
        } else {
            blocks.forEach(action);
        }
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/Set;forEach(Ljava/util/function/Consumer;)V", ordinal = 1), remap = false)
    private void argentum$items(Set<?> items, Consumer<Object> action) {
        if (!SharedModelWork.startedFromKnownLocations()) {
            items.forEach(action);
            SharedModelWork.rememberRegistryLocations(this.topLevelModelLocations, this.namespacesWithModels);
        }
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/resources/FileToIdConverter;listMatchingResources(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"),
            remap = false)
    private Map<ResourceLocation, Resource> argentum$itemModelFiles(FileToIdConverter lister, ResourceManager manager) {
        return SharedModelWork.itemModelFiles(lister, manager);
    }
}
