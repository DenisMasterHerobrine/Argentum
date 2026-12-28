package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.OtherMods;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ReloadableResourceManager.class)
public abstract class ReloadableResourceManagerMixin {
    @ModifyArg(method = "createReload", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/resources/SimpleReloadInstance;create(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/List;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;Ljava/util/concurrent/CompletableFuture;Z)Lnet/minecraft/server/packs/resources/ReloadInstance;"), index = 5)
    private boolean argentum$profileStartupReloads(boolean profiled) {
        //? if fabric
        /*LaunchBridge.modsConstructed();*/
        // The timed reload hands listeners profilers only one thread may use, where the usual one hands them some that do nothing: mods do not expect it.
        //? if !neoforge {
        /*if (!Boolean.getBoolean("argentum.time_reloads")) {
            return profiled;
        }
        *///?}
        return profiled || LaunchBridge.startupInProgress() && !OtherMods.modernFixStallsTimedReloads();
    }
}
