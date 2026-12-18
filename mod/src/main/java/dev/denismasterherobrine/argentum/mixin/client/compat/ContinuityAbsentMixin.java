package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.compat.ContinuityEmissives;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(MultiPackResourceManager.class)
public abstract class ContinuityAbsentMixin {
    @WrapMethod(method = "getResource")
    private Optional<Resource> argentum$known(ResourceLocation location, Operation<Optional<Resource>> original) {
        if (ContinuityEmissives.absent(location)) {
            if (LaunchBridge.feature("verify", false) && original.call(location).isPresent()) {
                LogUtils.getLogger().error("VERIFY MISMATCH: {} exists although it was not found ahead", location);
            }
            return Optional.empty();
        }
        return original.call(location);
    }
}
