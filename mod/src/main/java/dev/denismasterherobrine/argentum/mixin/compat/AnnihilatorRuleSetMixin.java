package dev.denismasterherobrine.argentum.mixin.compat;

import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.AnnihilatorCompat;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.denismasterherobrine.dominionannihilator.config.RuleSet", remap = false)
public abstract class AnnihilatorRuleSetMixin {
    @Unique
    private static final boolean ARGENTUM$VERIFY = LaunchBridge.feature("verify", false);

    @Inject(method = "match", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void argentum$noRuleMatches(ResourceKey<? extends Registry<?>> registry, ResourceLocation id, CallbackInfoReturnable<Object> cir) {
        if (!ARGENTUM$VERIFY && AnnihilatorCompat.noRuleMatches(this, registry, id)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "match", at = @At("RETURN"), remap = false, require = 0)
    private void argentum$verify(ResourceKey<? extends Registry<?>> registry, ResourceLocation id, CallbackInfoReturnable<Object> cir) {
        if (ARGENTUM$VERIFY && cir.getReturnValue() != null && AnnihilatorCompat.noRuleMatches(this, registry, id)) {
            com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: a rule of Dominion Annihilator matches {}", id);
        }
    }
}
