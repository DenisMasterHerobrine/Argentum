package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.font.GlyphProvider;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.mixin.client.ReloadableResourceManagerAccessor;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FontManager.class)
public abstract class FontManagerSharingMixin {
    @Shadow
    @Final
    private List<GlyphProvider> providersToClose;

    @Unique
    private volatile ResourceManager argentum$reloadResources;
    @Unique
    private volatile CompletableFuture<?> argentum$reloadFonts;
    @Unique
    private Object argentum$lastApplied;

    @WrapOperation(method = "reload", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/font/FontManager;prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"), require = 0)
    private CompletableFuture<?> argentum$rememberReloadFonts(FontManager self, ResourceManager resources, Executor executor, Operation<CompletableFuture<?>> original) {
        argentum$reloadFonts = null;
        CompletableFuture<?> fonts = original.call(self, resources, executor);
        argentum$reloadResources = resources;
        argentum$reloadFonts = fonts;
        return fonts;
    }

    @Inject(method = "prepare", at = @At("HEAD"), cancellable = true, require = 0)
    private void argentum$shareReloadFonts(ResourceManager resources, Executor executor, CallbackInfoReturnable<CompletableFuture<?>> cir) {
        CompletableFuture<?> fonts = argentum$reloadFonts;
        if (fonts != null && argentum$sameResources(resources, argentum$reloadResources)) {
            long start = System.nanoTime();
            fonts.whenComplete((preparation, error) -> LaunchBridge.mark(String.format(
                    "compat.fonts.shared (a second font load joined the reload's; its result came %d ms later)", (System.nanoTime() - start) / 1_000_000L)));
            cir.setReturnValue(fonts);
        }
    }

    @Inject(method = "apply", at = @At("HEAD"), require = 0)
    private void argentum$keepSharedProviders(@Coerce Object preparation, ProfilerFiller profiler, CallbackInfo ci) {
        CompletableFuture<?> fonts = argentum$reloadFonts;
        if (fonts != null && fonts.isDone() && fonts.getNow(null) != preparation) {
            argentum$reloadFonts = null;
        }
        if (preparation == argentum$lastApplied) {
            providersToClose.clear();
        }
        argentum$lastApplied = preparation;
    }

    @Unique
    private static boolean argentum$sameResources(ResourceManager a, ResourceManager reload) {
        if (a == null || reload == null) {
            return false;
        }
        if (a == reload) {
            return true;
        }
        return a instanceof ReloadableResourceManager r && ((ReloadableResourceManagerAccessor) r).argentum$getResources() == reload;
    }
}
